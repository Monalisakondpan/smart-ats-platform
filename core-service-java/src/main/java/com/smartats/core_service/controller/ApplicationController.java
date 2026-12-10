package com.smartats.core_service.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.smartats.core_service.dto.AiAnalysisResponse;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.MyApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.dto.StageUpdateRequest;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.AiAnalysisService;
import com.smartats.core_service.service.ApplicationService;
import com.smartats.core_service.service.Paging;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

@RestController
@Tag(name = "Applications", description = "Applying, candidate lists and stage changes")
@RequestMapping("/api/applications")
public class ApplicationController {

    private final ApplicationService applicationService;
    private final AiAnalysisService aiAnalysisService;

    public ApplicationController(ApplicationService applicationService, AiAnalysisService aiAnalysisService) {
        this.applicationService = applicationService;
        this.aiAnalysisService = aiAnalysisService;
    }

    @Operation(summary = "Apply to a job with a PDF resume (candidate)", description = "The resume is scored in the background; poll the candidate's applications for the result.")
    @PostMapping
    public ResponseEntity<ApplicationResponse> applyForJob(
            @RequestParam("jobId") Integer jobId,
            @RequestParam("resume") MultipartFile resume,
            @AuthenticationPrincipal AuthUser candidate) throws IOException {
        ApplicationResponse saved = applicationService.submitApplication(jobId, candidate, resume);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    /** Candidate: my own applications and where each one stands. */
    @Operation(summary = "My applications (candidate)", description = "A rejection becomes visible only after the notice delay (48 hours by default).")
    @GetMapping("/mine")
    public PageResponse<MyApplicationResponse> getMyApplications(
            @AuthenticationPrincipal AuthUser candidate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return applicationService.getMyApplications(candidate, page, size);
    }

    @Operation(summary = "Ranked candidates for one of my jobs (recruiter)", description = "Highest score first. Another recruiter's job answers 404.")
    @GetMapping("/job/{jobId}")
    public PageResponse<ApplicationResponse> getCandidatesByJob(
            @PathVariable Integer jobId,
            @AuthenticationPrincipal AuthUser recruiter,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return applicationService.getRankedCandidatesForJob(jobId, recruiter, page, size);
    }

    /** Recruiter who owns the job: the AI's reading of this resume (a suggestion, never a decision). */
    @Operation(summary = "Export the candidates of one of my jobs as CSV (recruiter)",
            description = "All candidates, best match first, for spreadsheets or other HR systems. "
                    + "Another recruiter's job answers 404.")
    @GetMapping(value = "/job/{jobId}/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportCandidates(@PathVariable Integer jobId,
                                                   @AuthenticationPrincipal AuthUser recruiter) {
        String csv = applicationService.exportCandidatesCsv(jobId, recruiter);
        // The byte order mark makes Excel read the file as UTF-8 (names like "Zoë" stay intact).
        byte[] body = ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("job-" + jobId + "-candidates.csv").build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store") // personal data: keep it out of caches
                .body(body);
    }

    @Operation(summary = "AI analysis of one application (recruiter)", description = "Per skill: FOUND with a quote from the resume, NOT_FOUND, or UNVERIFIED. A suggestion, not a decision.")
    @GetMapping("/{id}/ai-analysis")
    public AiAnalysisResponse getAiAnalysis(@PathVariable Integer id,
                                            @AuthenticationPrincipal AuthUser recruiter) {
        return aiAnalysisService.getForRecruiter(id, recruiter);
    }

    @Operation(summary = "Download the resume PDF", description = "Only the candidate who applied and the job's recruiter. Anyone else gets 404.")
    @GetMapping("/{id}/resume")
    public ResponseEntity<Resource> downloadResume(@PathVariable Integer id,
                                                   @AuthenticationPrincipal AuthUser user) {
        Path path = applicationService.getResumePath(id, user);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"resume-" + id + ".pdf\"")
                .body(new FileSystemResource(path));
    }

    @Operation(summary = "Move a candidate to the next stage (recruiter)", description = "Allowed: APPLIED→SCREENING→INTERVIEW→OFFER, or REJECTED from any open stage.")
    @PatchMapping("/{id}/stage")
    public ApplicationResponse updateApplicationStage(
            @PathVariable Integer id,
            @RequestBody StageUpdateRequest payload,
            @AuthenticationPrincipal AuthUser recruiter) {
        return applicationService.updateStage(id, payload.stage(), recruiter);
    }
}
