package com.smartats.core_service.assistant;

import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.exception.ServiceBusyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Any service that speaks the OpenAI chat-completions format (Groq by default), over plain HTTPS.
 * The same three settings as the Python AI worker: LLM_BASE_URL, LLM_MODEL, LLM_API_KEY.
 */
@Component
public class OpenAiCompatibleChatModel implements ChatModel {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleChatModel.class);

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final String reasoningEffort;
    private final JsonMapper json;

    public OpenAiCompatibleChatModel(@Value("${app.llm.base-url}") String baseUrl,
                                     @Value("${app.llm.api-key:}") String apiKey,
                                     @Value("${app.llm.model}") String model,
                                     @Value("${app.llm.timeout:30s}") Duration timeout,
                                     @Value("${app.llm.reasoning-effort:}") String reasoningEffort,
                                     JsonMapper json) {
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) {
            throw new IllegalArgumentException("app.llm.base-url must start with https://");
        }
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions");
        this.apiKey = apiKey.strip();
        this.model = model;
        this.timeout = timeout;
        this.reasoningEffort = reasoningEffort.strip();
        this.json = json;
    }

    @Override
    public boolean isConfigured() {
        return !apiKey.isEmpty();
    }

    @Override
    public String modelName() {
        return model;
    }

    @Override
    public Reply complete(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        // When the model writes a tool request the provider cannot parse, the same request at
        // temperature 0 gives the same broken output, so each retry adds a little randomness.
        for (double temperature : RETRY_TEMPERATURES) {
            try {
                return complete(messages, tools, temperature);
            } catch (MalformedToolCallException e) {
                log.info("Assistant model wrote a malformed tool call at temperature {}", temperature);
            }
        }
        throw unavailable();
    }

    /** The first try, then two retries. Measured live: about 1 in 3 questions needs a retry. */
    private static final double[] RETRY_TEMPERATURES = {0, 0.4, 0.7};

    /** Thrown for the provider's "tool_use_failed" (HTTP 400): worth one retry. */
    static class MalformedToolCallException extends RuntimeException {
        MalformedToolCallException() {
            super(null, null, false, false);
        }
    }

    private Reply complete(List<Map<String, Object>> messages, List<Map<String, Object>> tools, double temperature) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", temperature);
        body.put("messages", messages);
        body.put("tools", tools);
        if (!reasoningEffort.isEmpty()) {
            // Reasoning models think before answering, and those tokens count against the
            // provider's per-minute limit. "low" keeps a question well inside it. Empty = not sent.
            body.put("reasoning_effort", reasoningEffort);
        }
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    // The default Java client name can be blocked by the provider's bot protection.
                    .header("User-Agent", "smart-ats-core-service/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception e) {
            log.warn("Assistant model call failed: {}", e.getClass().getSimpleName());
            throw unavailable();
        }
        if (response.statusCode() == 429) {
            long wait = response.headers().firstValue("Retry-After").map(OpenAiCompatibleChatModel::seconds).orElse(30L);
            throw new ServiceBusyException(wait); // their rate limit: 503 busy, with when to retry
        }
        if (response.statusCode() != 200) {
            // Only the provider's error code (for example "tool_use_failed"): the message can quote
            // the conversation, which contains candidate names.
            String code = errorCode(response.body());
            log.warn("Assistant model answered HTTP {} ({})", response.statusCode(), code);
            if (response.statusCode() == 400 && "tool_use_failed".equals(code)) {
                throw new MalformedToolCallException();
            }
            throw unavailable();
        }
        return parse(response.body());
    }

    private Reply parse(String body) {
        try {
            JsonNode root = json.readTree(body);
            JsonNode message = root.path("choices").path(0).path("message");
            List<ToolCall> calls = new ArrayList<>();
            for (JsonNode call : message.path("tool_calls")) {
                calls.add(new ToolCall(call.path("id").asString(), call.path("function").path("name").asString(),
                        call.path("function").path("arguments").asString("{}")));
            }
            JsonNode usage = root.path("usage");
            String content = message.path("content").isString() ? message.path("content").asString() : null;
            return new Reply(content, calls, usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0));
        } catch (Exception e) {
            log.warn("Unreadable answer from the assistant model");
            throw unavailable();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is unavailable right now. Try again later.");
    }

    /** The "code" (or "type") of an OpenAI-style error body, or "unknown". */
    private String errorCode(String body) {
        try {
            JsonNode error = json.readTree(body).path("error");
            String code = error.path("code").asString("");
            String value = code.isEmpty() ? error.path("type").asString("unknown") : code;
            return value.replaceAll("[^A-Za-z0-9_.-]", "").substring(0, Math.min(40, value.replaceAll("[^A-Za-z0-9_.-]", "").length()));
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static long seconds(String value) {
        try {
            return Math.max(1, (long) Double.parseDouble(value));
        } catch (NumberFormatException e) {
            return 30;
        }
    }
}
