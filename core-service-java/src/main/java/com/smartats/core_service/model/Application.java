package com.smartats.core_service.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

// @DynamicUpdate: when Java saves, it writes ONLY the changed columns.
// Without it, moving a stage could overwrite the score that Python just saved.
@Entity
@DynamicUpdate
@Table(name = "applications")
public class Application {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "job_id", nullable = false)
    private Integer jobId;

    @Column(name = "candidate_id", nullable = false)
    private Integer candidateId;

    @Column(name = "resume_file_path", nullable = false)
    private String resumeFilePath;

    @Column(nullable = false)
    private String stage = "APPLIED";

    // PENDING -> DONE | NO_TEXT | FAILED (set by the Python worker)
    @Column(name = "parse_status", nullable = false)
    private String parseStatus = "PENDING";

    @Column(name = "match_score", precision = 5, scale = 2)
    private BigDecimal matchScore = BigDecimal.ZERO;

    @Column(name = "extracted_skills", columnDefinition = "text[]")
    private List<String> extractedSkills;

    @Column(name = "applied_at", updatable = false)
    private LocalDateTime appliedAt = LocalDateTime.now();

    /** The stage before the last change: the candidate keeps seeing it while a rejection waits. */
    @Column(name = "previous_stage")
    private String previousStage;

    /** When the stage last changed. */
    @Column(name = "stage_changed_at")
    private LocalDateTime stageChangedAt;

    /**
     * What the ATS decided once the resume was scored (the Python scorer sets it): ADVANCED,
     * NEEDS_REVIEW or REJECTED. OVERRIDDEN = a recruiter moved an automatic rejection back.
     */
    @Column(name = "ats_decision")
    private String atsDecision;

    /** Why it scored so, as JSON (the Python scorer writes it; Java only reads it). */
    @Column(name = "score_breakdown", columnDefinition = "jsonb", insertable = false, updatable = false)
    private String scoreBreakdown;

    // Getters and Setters
    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }

    public Integer getJobId() { return jobId; }
    public void setJobId(Integer jobId) { this.jobId = jobId; }

    public Integer getCandidateId() { return candidateId; }
    public void setCandidateId(Integer candidateId) { this.candidateId = candidateId; }

    public String getResumeFilePath() { return resumeFilePath; }
    public void setResumeFilePath(String resumeFilePath) { this.resumeFilePath = resumeFilePath; }

    public String getStage() { return stage; }
    public void setStage(String stage) { this.stage = stage; }

    public String getPreviousStage() { return previousStage; }
    public void setPreviousStage(String previousStage) { this.previousStage = previousStage; }

    public String getScoreBreakdown() { return scoreBreakdown; }
    public void setScoreBreakdown(String scoreBreakdown) { this.scoreBreakdown = scoreBreakdown; }
    public String getAtsDecision() { return atsDecision; }
    public void setAtsDecision(String atsDecision) { this.atsDecision = atsDecision; }
    public LocalDateTime getStageChangedAt() { return stageChangedAt; }
    public void setStageChangedAt(LocalDateTime stageChangedAt) { this.stageChangedAt = stageChangedAt; }

    public String getParseStatus() { return parseStatus; }
    public void setParseStatus(String parseStatus) { this.parseStatus = parseStatus; }

    public BigDecimal getMatchScore() { return matchScore; }
    public void setMatchScore(BigDecimal matchScore) { this.matchScore = matchScore; }

    public List<String> getExtractedSkills() { return extractedSkills; }
    public void setExtractedSkills(List<String> extractedSkills) { this.extractedSkills = extractedSkills; }

    public LocalDateTime getAppliedAt() { return appliedAt; }
    public void setAppliedAt(LocalDateTime appliedAt) { this.appliedAt = appliedAt; }
}
