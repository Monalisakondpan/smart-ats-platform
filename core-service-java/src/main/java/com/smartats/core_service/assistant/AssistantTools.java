package com.smartats.core_service.assistant;

import com.smartats.core_service.dto.AiAnalysisResponse;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.dto.ResumeSearchResponse;
import com.smartats.core_service.dto.SuggestionResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.AiAnalysisService;
import com.smartats.core_service.service.ApplicationService;
import com.smartats.core_service.service.JobService;
import com.smartats.core_service.service.ResumeSearchService;
import com.smartats.core_service.service.SuggestionService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The only things the assistant can do: four READ-ONLY tools. Each one calls the same service
 * method the dashboard uses, as the logged-in recruiter, so the model can never see more than that
 * recruiter could see themselves (another recruiter's job is "not found", as in the API).
 * Nothing here changes data: moving a candidate stays a person's click in the dashboard.
 * Emails are never passed to the model (it does not need them).
 */
@Component
public class AssistantTools {

    /** What the model sees of a tool result at most (bounds tokens, and so cost). */
    static final int MAX_RESULT_CHARS = 3_000; // every model turn re-sends all earlier results
    static final int MAX_CANDIDATES = 20;

    /** One tool run: what to tell the model, and a one-line note for the recruiter. */
    public record Result(boolean ok, String json, String note) {
    }

    private final JobService jobs;
    private final ApplicationService applications;
    private final AiAnalysisService analyses;
    private final ResumeSearchService search;
    private final SuggestionService suggestions;
    private final ChatModel model;
    private final JsonMapper json;

    public AssistantTools(JobService jobs, ApplicationService applications, AiAnalysisService analyses,
                          ResumeSearchService search, SuggestionService suggestions, ChatModel model,
                          JsonMapper json) {
        this.jobs = jobs;
        this.applications = applications;
        this.analyses = analyses;
        this.search = search;
        this.suggestions = suggestions;
        this.model = model;
        this.json = json;
    }

    /** The tool descriptions sent to the model (JSON Schema for each tool's arguments). */
    public List<Map<String, Object>> definitions() {
        return List.of(
                tool("list_my_jobs", "List the recruiter's open jobs: id, title and required skills.", Map.of()),
                tool("get_ranked_candidates",
                        "Candidates of one of the recruiter's jobs, best keyword match first (top 5 unless limit is set): "
                                + "application id, "
                                + "name, match score (0-100), stage, and the required skills found in the resume.",
                        Map.of("job_id", Map.of("type", "integer"),
                                "limit", Map.of("type", "integer", "minimum", 1, "maximum", MAX_CANDIDATES)),
                        "job_id"),
                tool("get_ai_analysis",
                        "The AI's reading of one application's resume: per required skill FOUND (with the "
                                + "resume line as evidence), NOT_FOUND or UNVERIFIED, plus a short summary.",
                        Map.of("application_id", Map.of("type", "integer")), "application_id"),
                tool("search_resumes",
                        "Search the resumes sent to the recruiter's jobs by meaning and by words. Returns the best "
                                + "matching passage of each resume.",
                        Map.of("query", Map.of("type", "string"), "job_id", Map.of("type", "integer")), "query"),
                tool("suggest_stage_change",
                        "PROPOSE moving one candidate forward. It does not move them: the recruiter must approve "
                                + "it in the dashboard. Only SCREENING or INTERVIEW; never rejections or offers. "
                                + "Give a short, job-related reason based on what the tools returned.",
                        Map.of("application_id", Map.of("type", "integer"),
                                "to_stage", Map.of("type", "string", "enum", List.copyOf(SuggestionService.AI_MAY_SUGGEST)),
                                "reason", Map.of("type", "string")),
                        "application_id", "to_stage", "reason"));
    }

    public Result run(String name, String argumentsJson, AuthUser recruiter) {
        JsonNode args;
        try {
            args = json.readTree(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson);
        } catch (Exception e) {
            return error("The arguments were not valid JSON.", "unreadable arguments");
        }
        try {
            return switch (name) {
                case "list_my_jobs" -> listMyJobs(recruiter);
                case "get_ranked_candidates" -> rankedCandidates(recruiter, requiredInt(args, "job_id"),
                        Math.clamp(args.path("limit").asInt(5), 1, MAX_CANDIDATES));
                case "get_ai_analysis" -> aiAnalysis(recruiter, requiredInt(args, "application_id"));
                case "search_resumes" -> searchResumes(recruiter, args.path("query").asString(""),
                        args.path("job_id").isIntegralNumber() ? args.path("job_id").asInt() : null);
                case "suggest_stage_change" -> suggest(recruiter, requiredInt(args, "application_id"),
                        args.path("to_stage").asString(""), args.path("reason").asString(""));
                default -> error("There is no tool called " + name + ".", "unknown tool");
            };
        } catch (ApiException e) { // not found, not allowed, bad input: tell the model, do not fail
            return error(e.getMessage(), e.getStatus().value() == 404 ? "not found" : e.getMessage());
        }
    }

    private Result listMyJobs(AuthUser recruiter) {
        PageResponse<Job> page = jobs.getMyOpenJobs(recruiter, 0, 50);
        List<Map<String, Object>> list = page.items().stream()
                .map(job -> map("job_id", job.getId(), "title", job.getTitle(), "required_skills", job.getRequiredSkills()))
                .toList();
        return ok(Map.of("open_jobs", list), list.size() + (list.size() == 1 ? " job" : " jobs"));
    }

    private Result rankedCandidates(AuthUser recruiter, int jobId, int limit) {
        PageResponse<ApplicationResponse> page = applications.getRankedCandidatesForJob(jobId, recruiter, 0, limit);
        List<Map<String, Object>> list = page.items().stream()
                .map(app -> map("application_id", app.id(), "name", app.candidateName(),
                        "match_score", app.matchScore(), "stage", app.stage(), "scoring", app.parseStatus(),
                        "skills_found", app.extractedSkills()))
                .toList();
        return ok(Map.of("job_id", jobId, "total_candidates", page.totalItems(), "candidates", list),
                list.size() + " of " + page.totalItems() + " candidates");
    }

    private Result aiAnalysis(AuthUser recruiter, int applicationId) {
        AiAnalysisResponse analysis = analyses.getForRecruiter(applicationId, recruiter);
        return ok(map("application_id", applicationId, "status", analysis.status(), "summary", analysis.summary(),
                "skills", analysis.skills()), "analysis " + analysis.status().toLowerCase().replace('_', ' '));
    }

    private Result searchResumes(AuthUser recruiter, String query, Integer jobId) {
        ResumeSearchResponse found = search.search(recruiter, query, jobId);
        List<Map<String, Object>> list = found.results().stream()
                .map(hit -> map("application_id", hit.applicationId(), "name", hit.candidateName(),
                        "job_title", hit.jobTitle(), "stage", hit.stage(), "passage", hit.passage(),
                        "matched_by", hit.matchedBy()))
                .toList();
        return ok(Map.of("query", found.query(), "results", list),
                list.size() + (list.size() == 1 ? " resume" : " resumes"));
    }

    private Result suggest(AuthUser recruiter, int applicationId, String toStage, String reason) {
        SuggestionResponse created = suggestions.suggest(recruiter, applicationId, toStage, reason, model.modelName());
        return ok(map("suggestion_id", created.id(), "status", "PENDING",
                        "message", "Saved as a suggestion. Nothing has changed until the recruiter approves it."),
                "suggested " + created.toStage().toLowerCase() + ", awaiting approval");
    }

    private Result ok(Object value, String note) {
        String text = json.writeValueAsString(value);
        if (text.length() > MAX_RESULT_CHARS) {
            text = text.substring(0, MAX_RESULT_CHARS) + "...(cut)";
        }
        return new Result(true, text, note);
    }

    private Result error(String message, String note) {
        return new Result(false, json.writeValueAsString(Map.of("error", message)), note);
    }

    private static int requiredInt(JsonNode args, String field) {
        if (!args.path(field).isIntegralNumber()) {
            throw ApiException.badRequest(field + " must be a whole number.");
        }
        return args.path(field).asInt();
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> properties,
                                            String... required) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of(required));
        return Map.of("type", "function",
                "function", Map.of("name", name, "description", description, "parameters", parameters));
    }

    /** Like Map.of, but keeps the order and allows null values (a missing summary, a score not yet set). */
    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            result.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return result;
    }
}
