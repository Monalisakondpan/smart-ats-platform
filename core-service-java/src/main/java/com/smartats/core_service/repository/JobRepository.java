package com.smartats.core_service.repository;

import com.smartats.core_service.model.Job;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JobRepository extends JpaRepository<Job, Integer> {
    // One page at a time. The Pageable carries the page number, size and order (see JobService).
    Page<Job> findByStatus(String status, Pageable pageable);

    Page<Job> findByRecruiterIdAndStatus(Integer recruiterId, String status, Pageable pageable);
}
