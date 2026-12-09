package com.smartats.core_service.repository;

import com.smartats.core_service.model.Job;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface JobRepository extends JpaRepository<Job, Integer> {
    List<Job> findByStatus(String status);

    List<Job> findByRecruiterIdAndStatus(Integer recruiterId, String status);
}
