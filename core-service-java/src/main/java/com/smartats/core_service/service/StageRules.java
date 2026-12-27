package com.smartats.core_service.service;

import com.smartats.core_service.exception.ApiException;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The hiring pipeline: which stage may move to which. A plain lookup table. */
public final class StageRules {

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "APPLIED", Set.of("SCREENING", "REJECTED"),
            "SCREENING", Set.of("INTERVIEW", "REJECTED"),
            "INTERVIEW", Set.of("OFFER", "REJECTED"),
            "OFFER", Set.of(),
            "REJECTED", Set.of()
    );

    private StageRules() {
    }

    /** Returns the cleaned target stage, or throws a 400 error if the move is not allowed. */
    public static String requireValidTransition(String from, String to) {
        return requireValidTransition(from, to, false);
    }

    /**
     * The same, for an application the ATS rejected by itself: a recruiter may move such a
     * rejection back to SCREENING (a person overrules the machine). A rejection a person made
     * stays final.
     */
    public static String requireValidTransition(String from, String to, boolean rejectedByAts) {
        if (rejectedByAts && "REJECTED".equals(from) && to != null
                && "SCREENING".equals(to.trim().toUpperCase(Locale.ROOT))) {
            return "SCREENING";
        }
        if (to == null || to.isBlank()) {
            throw ApiException.badRequest("Stage is required.");
        }
        String target = to.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED.containsKey(target)) {
            throw ApiException.badRequest("Unknown stage.");
        }
        Set<String> next = (from == null) ? Set.of() : ALLOWED.getOrDefault(from, Set.of());
        if (!next.contains(target)) {
            throw ApiException.badRequest("Cannot move from " + from + " to " + target + ".");
        }
        return target;
    }
}
