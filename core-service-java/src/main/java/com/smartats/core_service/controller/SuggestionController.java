package com.smartats.core_service.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "AI suggestions", description = "Human approval of AI suggestions")
@RequestMapping("/api/suggestions")
public class SuggestionController {

    private final SuggestionService suggestions;

    public SuggestionController(SuggestionService suggestions) {
        this.suggestions = suggestions;
    }

    @Operation(summary = "AI suggestions awaiting my decision (recruiter)")
    @GetMapping
    public List<SuggestionResponse> pending(@AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.pending(recruiter);
    }

    @Operation(summary = "Approve a suggestion (recruiter)", description = "Applies the stage change. If the candidate was moved since, the suggestion becomes OUTDATED instead.")
    @PostMapping("/{id}/approve")
    public SuggestionResponse approve(@PathVariable int id, @AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.approve(id, recruiter);
    }

    @Operation(summary = "Decline a suggestion (recruiter)", description = "Nothing changes for the candidate.")
    @PostMapping("/{id}/decline")
    public SuggestionResponse decline(@PathVariable int id, @AuthenticationPrincipal AuthUser recruiter) {
        return suggestions.decline(id, recruiter);
    }
}
