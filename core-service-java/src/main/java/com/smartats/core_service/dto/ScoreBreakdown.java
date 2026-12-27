package com.smartats.core_service.dto;

import java.util.List;
import java.util.Map;

/**
 * Why a resume scored as it did: the matched and missing keywords of each part of the job, with
 * the weight of each part. Written by the Python scorer (resume-engine-python/jd_keywords.py).
 */
public record ScoreBreakdown(
        Map<String, Double> weights,
        Part required,
        Part description,
        Part title,
        /* The keyword-only score, once the AI's evidence has changed it (null before that). */
        Double keywordScore) {

    /**
     * The keywords of one part of the job: found in the resume, and not found. For the required
     * skills, also the AI's checked verdict per skill (FOUND, UNVERIFIED, NOT_FOUND), if it ran.
     */
    public record Part(List<String> matched, List<String> missing, Map<String, String> ai) {
    }
}
