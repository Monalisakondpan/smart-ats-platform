package com.smartats.core_service.service;

import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.repository.UserRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class JobService {

    private static final int MAX_SKILLS = 30;

    private final JobRepository jobRepository;
    private final UserRepository userRepository;

    public JobService(JobRepository jobRepository, UserRepository userRepository) {
        this.jobRepository = jobRepository;
        this.userRepository = userRepository;
    }

    public List<Job> getOpenJobs() {
        return jobRepository.findByStatus("OPEN");
    }

    public Job createJob(CreateJobRequest request) {
        if (request == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        String title = request.title() == null ? "" : request.title().trim();
        if (title.isEmpty() || title.length() > 150) {
            throw ApiException.badRequest("Title is required (max 150 characters).");
        }
        String description = (request.description() == null || request.description().isBlank())
                ? "Open position"
                : request.description().trim();
        if (description.length() > 5000) {
            throw ApiException.badRequest("Description is too long (max 5000 characters).");
        }
        List<String> skills = cleanSkills(request.requiredSkills());

        if (request.recruiterId() == null) {
            throw ApiException.badRequest("recruiterId is required.");
        }
        userRepository.findById(request.recruiterId())
                .filter(user -> "RECRUITER".equals(user.getRole()))
                .orElseThrow(() -> ApiException.notFound("Recruiter not found."));

        // A new object every time: the client can never choose the id or overwrite another job.
        Job job = new Job();
        job.setRecruiterId(request.recruiterId());
        job.setTitle(title);
        job.setDescription(description);
        job.setRequiredSkills(skills);
        job.setStatus("OPEN");
        return jobRepository.save(job);
    }

    public Job setStatus(Integer jobId, String status) {
        String next = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!next.equals("OPEN") && !next.equals("CLOSED")) {
            throw ApiException.badRequest("Status must be OPEN or CLOSED.");
        }
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> ApiException.notFound("Job not found."));
        job.setStatus(next);
        return jobRepository.save(job);
    }

    private static List<String> cleanSkills(List<String> raw) {
        Map<String, String> unique = new LinkedHashMap<>();
        if (raw != null) {
            for (String skill : raw) {
                if (skill == null) {
                    continue;
                }
                String cleaned = skill.trim();
                if (cleaned.isEmpty()) {
                    continue;
                }
                if (cleaned.length() > 50) {
                    throw ApiException.badRequest("Each skill must be 50 characters or less.");
                }
                unique.putIfAbsent(cleaned.toLowerCase(Locale.ROOT), cleaned);
            }
        }
        if (unique.isEmpty()) {
            throw ApiException.badRequest("At least one required skill is needed.");
        }
        if (unique.size() > MAX_SKILLS) {
            throw ApiException.badRequest("Too many skills (max " + MAX_SKILLS + ").");
        }
        return new ArrayList<>(unique.values());
    }
}