package com.smartats.core_service;

import com.smartats.core_service.assistant.AssistantTools;
import com.smartats.core_service.assistant.ChatModel;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.dto.SuggestionResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.AiAnalysisService;
import com.smartats.core_service.service.ApplicationService;
import com.smartats.core_service.service.JobService;
import com.smartats.core_service.service.ResumeSearchService;
import com.smartats.core_service.service.SuggestionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The assistant's tools: read-only, always as the logged-in recruiter, and safe with bad input from the model. */
class AssistantToolsTest {

    static final AuthUser PRIYA = new AuthUser(1, "Priya Sharma", "recruiter@smartats.com", "RECRUITER");

    JobService jobs;
    ApplicationService applications;
    AiAnalysisService analyses;
    ResumeSearchService search;
    SuggestionService suggestions;
    AssistantTools tools;

    @BeforeEach
    void setUp() {
        jobs = mock(JobService.class);
        applications = mock(ApplicationService.class);
        analyses = mock(AiAnalysisService.class);
        search = mock(ResumeSearchService.class);
        suggestions = mock(SuggestionService.class);
        ChatModel model = mock(ChatModel.class);
        when(model.modelName()).thenReturn("fake-model");
        tools = new AssistantTools(jobs, applications, analyses, search, suggestions, model, JsonMapper.builder().build());
    }

    @SuppressWarnings("unchecked")
    @Test
    void fourToolsReadAndTheOnlyOtherOneCanJustProposeAForwardMove() {
        Set<String> names = tools.definitions().stream()
                .map(tool -> (String) ((Map<String, Object>) tool.get("function")).get("name"))
                .collect(Collectors.toSet());
        assertEquals(Set.of("list_my_jobs", "get_ranked_candidates", "get_ai_analysis", "search_resumes",
                "suggest_stage_change"), names);
        String suggest = tools.definitions().toString();
        assertTrue(suggest.contains("enum=[") && suggest.contains("INTERVIEW") && !suggest.contains("REJECTED,")
                && !suggest.contains("OFFER,"));
    }

    @Test
    void aSuggestionIsSavedForApprovalWithTheModelName() {
        when(suggestions.suggest(PRIYA, 41898, "INTERVIEW", "Has every required skill.", "fake-model"))
                .thenReturn(new SuggestionResponse(5, 41898, "Farhan Ali", 1, "Backend", "SCREENING", "INTERVIEW",
                        "Has every required skill.", "fake-model", "PENDING", LocalDateTime.now(), null));

        AssistantTools.Result result = tools.run("suggest_stage_change",
                "{\"application_id\":41898,\"to_stage\":\"INTERVIEW\",\"reason\":\"Has every required skill.\"}", PRIYA);

        assertTrue(result.ok());
        assertEquals("suggested interview, awaiting approval", result.note());
        assertTrue(result.json().contains("Nothing has changed until the recruiter approves it."));
        verifyNoInteractions(applications); // the tool never moves a candidate itself
    }

    @Test
    void candidateListsNeverIncludeEmailAddresses() {
        ApplicationResponse farhan = new ApplicationResponse(41898, 10, 7, "Farhan Ali", "farhan@example.com",
                "SCREENING", "DONE", new BigDecimal("100.00"), List.of("Java"), LocalDateTime.now(), null, null, null);
        when(applications.getRankedCandidatesForJob(eq(10), eq(PRIYA), eq(0), anyInt()))
                .thenReturn(new PageResponse<>(List.of(farhan), 0, 5, 1, 1));

        AssistantTools.Result result = tools.run("get_ranked_candidates", "{\"job_id\":10,\"limit\":5}", PRIYA);

        assertTrue(result.ok());
        assertTrue(result.json().contains("Farhan Ali"));
        assertFalse(result.json().contains("farhan@example.com"));
        assertFalse(result.json().contains("candidate_id"));
        verify(applications).getRankedCandidatesForJob(10, PRIYA, 0, 5); // as Priya, so her ownership rules apply
    }

    @Test
    void aJobThatIsNotMineComesBackAsAnErrorTheModelCanRead() {
        when(applications.getRankedCandidatesForJob(eq(99), eq(PRIYA), anyInt(), anyInt()))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "Job not found."));

        AssistantTools.Result result = tools.run("get_ranked_candidates", "{\"job_id\":99}", PRIYA);

        assertFalse(result.ok());
        assertEquals("not found", result.note());
        assertTrue(result.json().contains("Job not found."));
    }

    @Test
    void theLimitIsKeptInRange() {
        when(applications.getRankedCandidatesForJob(anyInt(), any(), anyInt(), anyInt()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        tools.run("get_ranked_candidates", "{\"job_id\":10,\"limit\":100000}", PRIYA);
        verify(applications).getRankedCandidatesForJob(10, PRIYA, 0, 20);
    }

    @Test
    void badInputFromTheModelNeverReachesTheServices() {
        assertFalse(tools.run("get_ranked_candidates", "not json", PRIYA).ok());
        assertFalse(tools.run("get_ranked_candidates", "{\"job_id\":\"ten\"}", PRIYA).ok());
        assertFalse(tools.run("get_ai_analysis", "{}", PRIYA).ok());
        AssistantTools.Result unknown = tools.run("move_to_interview", "{\"application_id\":1}", PRIYA);
        assertFalse(unknown.ok());
        assertEquals("unknown tool", unknown.note());
        verifyNoInteractions(applications, analyses, jobs, search, suggestions);
    }
}
