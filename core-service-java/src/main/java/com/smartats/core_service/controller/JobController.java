package com.smartats.core_service.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.dto.JobStatusRequest;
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

@RestController
@Tag(name = "Jobs", description = "Job postings")
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    /** Public: one page of open jobs, newest first. ?page=0&size=20 by default. */
    @Operation(summary = "List open jobs", description = "Public, newest first, paginated.")
    @GetMapping
    public PageResponse<Job> getOpenJobs(@RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return jobService.getOpenJobs(page, size);
    }

    /** Recruiter: one page of my own open jobs. */
    @Operation(summary = "List my open jobs (recruiter)", description = "Only the jobs this recruiter posted.")
    @GetMapping("/mine")
    public PageResponse<Job> getMyJobs(@AuthenticationPrincipal AuthUser recruiter,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = Paging.DEFAULT_SIZE) int size) {
        return jobService.getMyOpenJobs(recruiter, page, size);
    }

    @Operation(summary = "Post a job (recruiter)")
    @PostMapping
    public ResponseEntity<Job> createJob(@RequestBody CreateJobRequest request,
                                         @AuthenticationPrincipal AuthUser recruiter) {
        return ResponseEntity.status(HttpStatus.CREATED).body(jobService.createJob(request, recruiter));
    }

    @Operation(summary = "Open or close a job (recruiter)", description = "Only the job's own recruiter; any other job answers 404.")
    @PatchMapping("/{id}/status")
    public Job updateJobStatus(@PathVariable Integer id,
                               @RequestBody JobStatusRequest payload,
                               @AuthenticationPrincipal AuthUser recruiter) {
        return jobService.setStatus(id, payload.status(), recruiter);
    }
}
