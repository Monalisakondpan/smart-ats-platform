package com.smartats.core_service.controller;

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
@RequestMapping("/api/assistant")
public class AssistantController {

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) {
        this.assistant = assistant;
    }

    /** Recruiter: ask a question about my jobs and candidates. Read-only: it changes nothing. */
    @PostMapping("/ask")
    public AssistantResponse ask(@RequestBody AssistantRequest request, @AuthenticationPrincipal AuthUser recruiter) {
        return assistant.ask(recruiter, request == null ? null : request.question());
    }
}
