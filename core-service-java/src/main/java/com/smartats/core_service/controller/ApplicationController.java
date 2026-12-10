package com.smartats.core_service.controller;

import com.smartats.core_service.dto.AiAnalysisResponse;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.MyApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.AiAnalysisService;
import com.smartats.core_service.service.ApplicationService;
import com.smartats.core_service.service.Paging;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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
import java.nio.file.Path;
import java.util.Map;

@RestController
@RequestMapping("/api/applications")
public class ApplicationController {

    private final ApplicationService applicationService;
    private final AiAnalysisService aiAnalysisService;

    public ApplicationController(ApplicationService applicationService, AiAnalysisService aiAnalysisService) {
        this.applicationService = applicationService;
        this.aiAnalysisService = aiAnalysisService;
    }

    @PostMapping
    public ResponseEntity<ApplicationResponse> applyForJob(
            @RequestParam("jobId") Integer jobId,
            @RequestParam("resume") MultipartFile resume,
            @AuthenticationPrincipal AuthUser candidate) throws IOException {
        ApplicationResponse saved = applicationService.submitApplication(jobId, candidate, resume);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    /** Candidate: my own applications and where each one stands. */
    @GetMapping("/mine")
    public PageResponse<MyApplicationResponse> getMyApplications(
            @AuthenticationPrincipal AuthUser candidate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return applicationService.getMyApplications(candidate, page, size);
    }

    @GetMapping("/job/{jobId}")
    public PageResponse<ApplicationResponse> getCandidatesByJob(
            @PathVariable Integer jobId,
            @AuthenticationPrincipal AuthUser recruiter,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return applicationService.getRankedCandidatesForJob(jobId, recruiter, page, size);
    }

    /** Recruiter who owns the job: the AI's reading of this resume (a suggestion, never a decision). */
    @GetMapping("/{id}/ai-analysis")
    public AiAnalysisResponse getAiAnalysis(@PathVariable Integer id,
                                            @AuthenticationPrincipal AuthUser recruiter) {
        return aiAnalysisService.getForRecruiter(id, recruiter);
    }

    @GetMapping("/{id}/resume")
    public ResponseEntity<Resource> downloadResume(@PathVariable Integer id,
                                                   @AuthenticationPrincipal AuthUser user) {
        Path path = applicationService.getResumePath(id, user);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"resume-" + id + ".pdf\"")
                .body(new FileSystemResource(path));
    }

    @PatchMapping("/{id}/stage")
    public ApplicationResponse updateApplicationStage(
            @PathVariable Integer id,
            @RequestBody Map<String, String> payload,
            @AuthenticationPrincipal AuthUser recruiter) {
        return applicationService.updateStage(id, payload.get("stage"), recruiter);
    }
}
