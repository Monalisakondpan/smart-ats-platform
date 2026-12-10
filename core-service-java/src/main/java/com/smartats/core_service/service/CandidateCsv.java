package com.smartats.core_service.service;

import com.smartats.core_service.dto.ApplicationResponse;

import java.util.List;

/**
 * A job's candidates as CSV (RFC 4180), for spreadsheets and other HR systems.
 * Two safety rules: fields with commas, quotes or line breaks are quoted; and a field starting with
 * = + - @ (or a tab / carriage return) gets a leading apostrophe, so a spreadsheet shows it as text
 * instead of running it as a formula ("CSV injection": a candidate could type =HYPERLINK(...) as a name).
 */
public final class CandidateCsv {

    public static final String HEADER =
            "Rank,Candidate,Email,Stage,Match score,Scoring status,Skills found,Applied at\r\n";

    private CandidateCsv() {
    }

    public static String row(int rank, ApplicationResponse app) {
        List<String> skills = app.extractedSkills() == null ? List.of() : app.extractedSkills();
        return String.join(",",
                Integer.toString(rank),
                field(app.candidateName()),
                field(app.candidateEmail()),
                field(app.stage()),
                app.matchScore() == null ? "" : app.matchScore().toPlainString(),
                field(app.parseStatus()),
                field(String.join("; ", skills)),
                app.appliedAt() == null ? "" : app.appliedAt().withNano(0).toString()) + "\r\n";
    }

    static String field(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String safe = "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
        boolean needsQuotes = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        return needsQuotes ? "\"" + safe.replace("\"", "\"\"") + "\"" : safe;
    }
}
