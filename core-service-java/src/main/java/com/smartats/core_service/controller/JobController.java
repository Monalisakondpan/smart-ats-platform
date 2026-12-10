package com.smartats.core_service.controller;

import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.JobService;
import com.smartats.core_service.service.Paging;
import org.springframework.http.HttpStatus;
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

import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    /** Public: one page of open jobs, newest first. ?page=0&size=20 by default. */
    @GetMapping
    public PageResponse<Job> getOpenJobs(@RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return jobService.getOpenJobs(page, size);
    }

    /** Recruiter: one page of my own open jobs. */
    @GetMapping("/mine")
    public PageResponse<Job> getMyJobs(@AuthenticationPrincipal AuthUser recruiter,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return jobService.getMyOpenJobs(recruiter, page, size);
    }

    @PostMapping
    public ResponseEntity<Job> createJob(@RequestBody CreateJobRequest request,
                                         @AuthenticationPrincipal AuthUser recruiter) {
        return ResponseEntity.status(HttpStatus.CREATED).body(jobService.createJob(request, recruiter));
    }

    @PatchMapping("/{id}/status")
    public Job updateJobStatus(@PathVariable Integer id,
                               @RequestBody Map<String, String> payload,
                               @AuthenticationPrincipal AuthUser recruiter) {
        return jobService.setStatus(id, payload.get("status"), recruiter);
    }
}
