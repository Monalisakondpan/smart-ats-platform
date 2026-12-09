package com.smartats.core_service.repository;

import com.smartats.core_service.model.Application;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ApplicationRepository extends JpaRepository<Application, Integer> {
    // Best score first. On a tie, the person who applied first comes first.
    List<Application> findByJobIdOrderByMatchScoreDescAppliedAtAsc(Integer jobId);

    // A candidate's own applications, newest first
    List<Application> findByCandidateIdOrderByAppliedAtDesc(Integer candidateId);

    // Checks if a candidate already applied to this job
    boolean existsByJobIdAndCandidateId(Integer jobId, Integer candidateId);
}
