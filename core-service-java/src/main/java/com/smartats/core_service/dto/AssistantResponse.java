package com.smartats.core_service.dto;

import java.util.List;

/**
 * @param answer the assistant's answer (plain text; an AI answer, to be checked)
 * @param steps  every tool it used, in order, so the recruiter can see where the answer came from
 */
public record AssistantResponse(String answer, List<Step> steps, String model) {

    /** One tool call: name, the arguments the model chose, whether it worked, and a short note. */
    public record Step(String tool, String arguments, boolean ok, String note) {
    }
}
