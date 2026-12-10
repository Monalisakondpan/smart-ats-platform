package com.smartats.core_service.assistant;

import java.util.List;
import java.util.Map;

/** A chat model that can ask for tools to be called (OpenAI chat-completions format). */
public interface ChatModel {

    /** The model's turn: either text (the answer) or tool calls to run first. */
    record Reply(String content, List<ToolCall> toolCalls, int promptTokens, int completionTokens) {
        public boolean wantsTools() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }

    /** One tool the model wants run. argumentsJson is the model's text: not trusted, parsed carefully. */
    record ToolCall(String id, String name, String argumentsJson) {
    }

    boolean isConfigured();

    String modelName();

    Reply complete(List<Map<String, Object>> messages, List<Map<String, Object>> tools);
}
