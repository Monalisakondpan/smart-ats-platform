package com.smartats.core_service.repository;

import com.smartats.core_service.model.Application;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApplicationRepository extends JpaRepository<Application, Integer> {
    // One page of a job's applications. The order (best score first) comes with the Pageable.
    Page<Application> findByJobId(Integer jobId, Pageable pageable);

    // One page of a candidate's own applications (newest first, also via the Pageable)
    Page<Application> findByCandidateId(Integer candidateId, Pageable pageable);

    // Checks if a candidate already applied to this job
    boolean existsByJobIdAndCandidateId(Integer jobId, Integer candidateId);
}
