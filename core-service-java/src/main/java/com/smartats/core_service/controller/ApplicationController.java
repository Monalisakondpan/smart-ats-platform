package com.smartats.core_service.controller;

import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.service.ApplicationService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/applications")
public class ApplicationController {

    private final ApplicationService applicationService;

    public ApplicationController(ApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    @PostMapping
    public ResponseEntity<ApplicationResponse> applyForJob(
            @RequestParam("jobId") Integer jobId,
            @RequestParam("candidateId") Integer candidateId,
            @RequestParam("resume") MultipartFile resume) throws IOException {
        ApplicationResponse saved = applicationService.submitApplication(jobId, candidateId, resume);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @GetMapping("/job/{jobId}")
    public List<ApplicationResponse> getCandidatesByJob(@PathVariable Integer jobId) {
        return applicationService.getRankedCandidatesForJob(jobId);
    }

    @GetMapping("/{id}/resume")
    public ResponseEntity<Resource> downloadResume(@PathVariable Integer id) {
        Path path = applicationService.getResumePath(id);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"resume-" + id + ".pdf\"")
                .body(new FileSystemResource(path));
    }

    @PatchMapping("/{id}/stage")
    public ApplicationResponse updateApplicationStage(
            @PathVariable Integer id,
            @RequestBody Map<String, String> payload) {
        return applicationService.updateStage(id, payload.get("stage"));
    }
}