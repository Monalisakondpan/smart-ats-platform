package com.smartats.core_service.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.smartats.core_service.assistant.AssistantService;
import com.smartats.core_service.dto.AssistantRequest;
import com.smartats.core_service.dto.AssistantResponse;
import com.smartats.core_service.security.AuthUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Assistant", description = "Read-only AI assistant")
@RequestMapping("/api/assistant")
public class AssistantController {

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) {
        this.assistant = assistant;
    }

    /** Recruiter: ask a question about my jobs and candidates. Read-only: it changes nothing. */
    @Operation(summary = "Ask the AI assistant (recruiter)", description = "It answers using read-only tools over the recruiter's own data, and may propose a stage change that waits for approval. 10 questions per 5 minutes.")
    @PostMapping("/ask")
    public AssistantResponse ask(@RequestBody AssistantRequest request, @AuthenticationPrincipal AuthUser recruiter) {
        return assistant.ask(recruiter, request == null ? null : request.question());
    }
}
