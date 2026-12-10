package com.smartats.core_service.controller;

import com.smartats.core_service.dto.ResumeSearchResponse;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.ResumeSearchService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/search")
public class SearchController {

    private final ResumeSearchService searchService;

    public SearchController(ResumeSearchService searchService) {
        this.searchService = searchService;
    }

    /** Recruiter: search the resumes sent to my jobs, by meaning and by words. */
    @GetMapping("/resumes")
    public ResumeSearchResponse searchResumes(@RequestParam("q") String query,
                                              @RequestParam(value = "jobId", required = false) Integer jobId,
                                              @AuthenticationPrincipal AuthUser recruiter) {
        return searchService.search(recruiter, query, jobId);
    }
}
