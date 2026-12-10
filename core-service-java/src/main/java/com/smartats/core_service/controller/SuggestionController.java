package com.smartats.core_service.controller;

import com.smartats.core_service.dto.SuggestionResponse;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.SuggestionService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** AI suggestions awaiting approval, and the recruiter's decision on each. */
@RestController
@RequestMapping("/api/suggestions")
public class SuggestionController {

    private final SuggestionService suggestions;

    public SuggestionController(SuggestionService suggestions) {
        this.suggestions = suggestions;
    }

    @GetMapping
    public List<SuggestionResponse> pending(@AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.pending(recruiter);
    }

    @PostMapping("/{id}/approve")
    public SuggestionResponse approve(@PathVariable int id, @AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.approve(id, recruiter);
    }

    @PostMapping("/{id}/decline")
    public SuggestionResponse decline(@PathVariable int id, @AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.decline(id, recruiter);
    }
}
