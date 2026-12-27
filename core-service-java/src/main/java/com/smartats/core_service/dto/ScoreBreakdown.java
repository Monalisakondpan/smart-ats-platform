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
        Part title) {

    /** The keywords of one part of the job: found in the resume, and not found. */
    public record Part(List<String> matched, List<String> missing) {
    }
}
