package com.smartats.core_service.service;

import com.smartats.core_service.dto.ResumeSearchResponse;
import com.smartats.core_service.dto.ResumeSearchResponse.Hit;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.ResumeSearchRepository;
import com.smartats.core_service.search.EmbeddingClient;
import com.smartats.core_service.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class ResumeSearchService {

    static final int MIN_QUERY = 2;
    static final int MAX_QUERY = 200;
    static final int MAX_RESULTS = 20;

    private static final Logger log = LoggerFactory.getLogger(ResumeSearchService.class);

    private final ResumeSearchRepository repository;
    private final EmbeddingClient embeddings;
    private final AtsMetrics metrics;
    private final double maxDistance;

    public ResumeSearchService(ResumeSearchRepository repository, EmbeddingClient embeddings, AtsMetrics metrics,
                               @Value("${app.search.max-distance:0.33}") double maxDistance) {
        this.repository = repository;
        this.embeddings = embeddings;
        this.metrics = metrics;
        this.maxDistance = maxDistance;
    }

    /** Searches only the resumes sent to this recruiter's own jobs (optionally one of them). */
    public ResumeSearchResponse search(AuthUser recruiter, String rawQuery, Integer jobId) {
        if (recruiter == null || !recruiter.isRecruiter()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only recruiters can search resumes.");
        }
        String query = rawQuery == null ? "" : rawQuery.strip().replaceAll("\\s+", " ");
        if (query.length() < MIN_QUERY || query.length() > MAX_QUERY) {
            throw ApiException.badRequest("Search for " + MIN_QUERY + " to " + MAX_QUERY + " characters.");
        }
        Optional<String> vector = embeddings.embed(query);
        List<Hit> hits = repository.search(recruiter.id(), jobId, query, vector.orElse(null), maxDistance,
                MAX_RESULTS);
        metrics.resumeSearch(vector.isPresent());
        // The question itself is not logged: recruiters may search for names (personal data).
        log.info("Resume search ({} chars, {}): {} results", query.length(),
                vector.isPresent() ? "meaning + words" : "words only", hits.size());
        return new ResumeSearchResponse(query, vector.isPresent(), hits);
    }
}
