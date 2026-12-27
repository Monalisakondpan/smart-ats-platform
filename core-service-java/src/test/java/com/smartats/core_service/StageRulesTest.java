package com.smartats.core_service;

import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.service.StageRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Plain unit tests. No database or RabbitMQ needed. */
class StageRulesTest {

    @Test
    void allowsNormalForwardMoves() {
        assertEquals("SCREENING", StageRules.requireValidTransition("APPLIED", "SCREENING"));
        assertEquals("INTERVIEW", StageRules.requireValidTransition("SCREENING", "INTERVIEW"));
        assertEquals("OFFER", StageRules.requireValidTransition("INTERVIEW", "OFFER"));
    }

    @Test
    void allowsRejectionFromAnyOpenStage() {
        assertEquals("REJECTED", StageRules.requireValidTransition("APPLIED", "REJECTED"));
        assertEquals("REJECTED", StageRules.requireValidTransition("SCREENING", "REJECTED"));
        assertEquals("REJECTED", StageRules.requireValidTransition("INTERVIEW", "REJECTED"));
    }

    @Test
    void acceptsLowercaseAndSpaces() {
        assertEquals("SCREENING", StageRules.requireValidTransition("APPLIED", " screening "));
    }

    @Test
    void blocksSkippingStages() {
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("APPLIED", "OFFER"));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("APPLIED", "INTERVIEW"));
    }

    @Test
    void blocksMovingFromFinalStages() {
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("OFFER", "REJECTED"));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("REJECTED", "APPLIED"));
    }

    @Test
    void aRecruiterMayOverruleAnAutomaticRejection() {
        assertEquals("SCREENING", StageRules.requireValidTransition("REJECTED", " screening ", true));
    }

    @Test
    void aRejectionByAPersonStaysFinal() {
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("REJECTED", "SCREENING"));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("REJECTED", "SCREENING", false));
    }

    @Test
    void anOverruledRejectionGoesBackToScreeningOnly() {
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("REJECTED", "INTERVIEW", true));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("REJECTED", "APPLIED", true));
    }

    @Test
    void blocksMissingOrUnknownStage() {
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("APPLIED", null));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("APPLIED", "  "));
        assertThrows(ApiException.class, () -> StageRules.requireValidTransition("APPLIED", "HIRED"));
    }
}
