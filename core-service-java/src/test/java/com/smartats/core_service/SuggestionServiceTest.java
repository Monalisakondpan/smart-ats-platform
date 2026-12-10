package com.smartats.core_service;

import com.smartats.core_service.dto.SuggestionResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.SuggestionRepository;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.ApplicationService;
import com.smartats.core_service.service.SuggestionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Human in the loop: the AI may only propose, and only a recruiter's approval moves anyone. */
class SuggestionServiceTest {

    static final AuthUser PRIYA = new AuthUser(1, "Priya Sharma", "recruiter@smartats.com", "RECRUITER");
    static final AuthUser RAHUL = new AuthUser(2, "Rahul Verma", "rahul@example.com", "CANDIDATE");
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 9, 0);
    static final Clock CLOCK = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);

    SuggestionRepository repository;
    ApplicationService applications;
    SimpleMeterRegistry registry;
    SuggestionService service;
    Application farhan;

    @BeforeEach
    void setUp() {
        repository = mock(SuggestionRepository.class);
        applications = mock(ApplicationService.class);
        registry = new SimpleMeterRegistry();
        service = new SuggestionService(repository, applications, new AtsMetrics(registry), CLOCK);
        farhan = new Application();
        farhan.setId(41898);
        farhan.setJobId(1);
        farhan.setStage("SCREENING");
        when(applications.requireRecruiterAccess(41898, PRIYA)).thenReturn(farhan);
    }

    static SuggestionResponse suggestion(String status, String fromStage) {
        return new SuggestionResponse(5, 41898, "Farhan Ali", 1, "Backend", fromStage, "INTERVIEW",
                "Has every required skill.", "fake-model", status, NOW, null);
    }

    @Test
    void aValidSuggestionIsSavedAsPendingAndMovesNobody() {
        when(repository.insert(41898, "SCREENING", "INTERVIEW", "Has every required skill.", "fake-model", 1, NOW))
                .thenReturn(5);
        when(repository.findById(5)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));

        SuggestionResponse saved = service.suggest(PRIYA, 41898, " interview ", "  Has every required skill. ", "fake-model");

        assertEquals("PENDING", saved.status());
        verify(applications, never()).updateStage(anyInt(), anyString(), any());
        assertEquals(1, registry.counter("ats.ai.suggestions", "event", "created").count());
    }

    @Test
    void theAiMayNeverSuggestARejectionOrAnOffer() {
        farhan.setStage("INTERVIEW");
        for (String stage : new String[] {"REJECTED", "OFFER", "APPLIED", "", null}) {
            ApiException e = assertThrows(ApiException.class,
                    () -> service.suggest(PRIYA, 41898, stage, "A long enough reason.", "m"));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus(), "stage " + stage);
        }
        verify(repository, never()).insert(anyInt(), any(), any(), any(), any(), anyInt(), any());
    }

    @Test
    void theSamePipelineRulesApplyAsForAManualMove() {
        farhan.setStage("APPLIED"); // APPLIED -> INTERVIEW skips screening
        assertThrows(ApiException.class, () -> service.suggest(PRIYA, 41898, "INTERVIEW", "A long enough reason.", "m"));
    }

    @Test
    void aReasonIsRequired() {
        assertThrows(ApiException.class, () -> service.suggest(PRIYA, 41898, "INTERVIEW", "good", "m"));
        assertThrows(ApiException.class, () -> service.suggest(PRIYA, 41898, "INTERVIEW", "x".repeat(401), "m"));
    }

    @Test
    void onlyOneOpenSuggestionPerCandidate() {
        when(repository.insert(anyInt(), any(), any(), any(), any(), anyInt(), any()))
                .thenThrow(new DuplicateKeyException("idx_ai_suggestions_one_pending"));
        ApiException e = assertThrows(ApiException.class,
                () -> service.suggest(PRIYA, 41898, "INTERVIEW", "A long enough reason.", "m"));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
    }

    @Test
    void notMyCandidateIsNotFound() {
        AuthUser arjun = new AuthUser(6, "Arjun Mehta", "recruiter2@smartats.com", "RECRUITER");
        when(applications.requireRecruiterAccess(41898, arjun)).thenThrow(ApiException.notFound("Application not found."));
        assertThrows(ApiException.class, () -> service.suggest(arjun, 41898, "INTERVIEW", "A long enough reason.", "m"));

        when(repository.findById(5)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () -> service.approve(5, arjun)).getStatus());
        verify(repository, never()).decide(anyInt(), anyString(), anyInt(), any());
    }

    @Test
    void approvingRecordsTheDecisionThenMovesTheCandidate() {
        when(repository.findById(5)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));
        when(repository.decide(5, "APPROVED", 1, NOW)).thenReturn(true);

        service.approve(5, PRIYA);

        var order = inOrder(repository, applications);
        order.verify(repository).decide(5, "APPROVED", 1, NOW);
        order.verify(applications).updateStage(41898, "INTERVIEW", PRIYA); // the normal, rule-checked move
        assertEquals(1, registry.counter("ats.ai.suggestions", "event", "approved").count());
    }

    @Test
    void ifTheCandidateWasMovedMeanwhileTheSuggestionIsOutdatedAndNothingMoves() {
        farhan.setStage("REJECTED"); // the recruiter rejected them by hand after the AI suggested
        when(repository.findById(5)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));
        when(repository.decide(5, "OUTDATED", 1, NOW)).thenReturn(true);

        service.approve(5, PRIYA);

        verify(repository).decide(5, "OUTDATED", 1, NOW);
        verify(applications, never()).updateStage(anyInt(), anyString(), any());
    }

    @Test
    void decliningMovesNobody() {
        when(repository.findById(5)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));
        when(repository.decide(5, "DECLINED", 1, NOW)).thenReturn(true);

        service.decline(5, PRIYA);

        verify(applications, never()).updateStage(anyInt(), anyString(), any());
        assertEquals(1, registry.counter("ats.ai.suggestions", "event", "declined").count());
    }

    @Test
    void aDecisionCannotBeMadeTwice() {
        when(repository.findById(5)).thenReturn(Optional.of(suggestion("APPROVED", "SCREENING")));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class, () -> service.decline(5, PRIYA)).getStatus());

        // Two clicks at the same moment: the database lets only one decision through.
        when(repository.findById(6)).thenReturn(Optional.of(suggestion("PENDING", "SCREENING")));
        when(repository.decide(6, "APPROVED", 1, NOW)).thenReturn(false);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class, () -> service.approve(6, PRIYA)).getStatus());
        verify(applications, never()).updateStage(anyInt(), anyString(), any());
    }

    @Test
    void candidatesCannotSeeOrDecideSuggestions() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class, () -> service.pending(RAHUL)).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class, () -> service.approve(5, RAHUL)).getStatus());
    }
}
