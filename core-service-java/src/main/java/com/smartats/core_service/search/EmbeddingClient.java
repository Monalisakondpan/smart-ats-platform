package com.smartats.core_service.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Asks the resume engine (Python, internal network only) to turn a search question into an
 * embedding. Any problem (down, slow, odd answer) gives an empty result instead of an error:
 * search then falls back to matching words only (graceful degradation).
 */
@Component
public class EmbeddingClient {

    public static final int DIMENSIONS = 384; // vector(384) in init.sql, bge-small in search_index.py

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);

    private final HttpClient http;
    private final URI endpoint;
    private final Duration timeout;
    private final JsonMapper json;

    public EmbeddingClient(@Value("${app.resume-engine.url:http://localhost:8000}") String baseUrl,
                           @Value("${app.search.embedding-timeout:2s}") Duration timeout,
                           JsonMapper json) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/internal/embed");
        this.timeout = timeout;
        this.json = json;
    }

    /** The question as pgvector text ("[0.1,0.2,...]"), or empty if the engine cannot answer now. */
    public Optional<String> embed(String question) {
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("text", question))))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Embedding service answered {}; searching by words only", response.statusCode());
                return Optional.empty();
            }
            JsonNode vector = json.readTree(response.body()).path("embedding");
            if (!vector.isArray() || vector.size() != DIMENSIONS) {
                log.warn("Embedding service sent {} numbers, expected {}; searching by words only",
                        vector.size(), DIMENSIONS);
                return Optional.empty();
            }
            StringBuilder text = new StringBuilder("[");
            for (int i = 0; i < vector.size(); i++) {
                text.append(i == 0 ? "" : ",").append(vector.get(i).asDouble());
            }
            return Optional.of(text.append(']').toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) { // down, timeout, unreadable answer: search still works by words
            log.warn("Embedding service unavailable ({}); searching by words only", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
