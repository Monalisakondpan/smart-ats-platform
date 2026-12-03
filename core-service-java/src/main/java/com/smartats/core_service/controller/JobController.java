package com.smartats.core_service.controller;

import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.service.JobService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    @GetMapping
    public List<Job> getOpenJobs() {
        return jobService.getOpenJobs();
    }

    @PostMapping
    public ResponseEntity<Job> createJob(@RequestBody CreateJobRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(jobService.createJob(request));
    }

    @PatchMapping("/{id}/status")
    public Job updateJobStatus(@PathVariable Integer id, @RequestBody Map<String, String> payload) {
        return jobService.setStatus(id, payload.get("status"));
    }
}