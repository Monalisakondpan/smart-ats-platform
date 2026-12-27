package com.smartats.core_service.service;

import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.security.AuthUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class JobService {

    private static final int MAX_SKILLS = 30;
    /** Newest job first; id breaks ties so no job shows on two pages. */
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final JobRepository jobRepository;

    public JobService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    /** Public job board: one page of open jobs, newest first. */
    public PageResponse<Job> getOpenJobs(int page, int size) {
        Page<Job> jobs = jobRepository.findByStatus("OPEN", Paging.of(page, size, NEWEST_FIRST));
        return PageResponse.of(jobs, jobs.getContent());
    }

    /** One page of a recruiter's own open jobs, newest first. */
    public PageResponse<Job> getMyOpenJobs(AuthUser recruiter, int page, int size) {
        Page<Job> jobs = jobRepository.findByRecruiterIdAndStatus(recruiter.id(), "OPEN",
                Paging.of(page, size, NEWEST_FIRST));
        return PageResponse.of(jobs, jobs.getContent());
    }

    public Job createJob(CreateJobRequest request, AuthUser recruiter) {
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
        int passMark = request.passMark() == null ? Job.DEFAULT_PASS_MARK : request.passMark();
        if (passMark < 0 || passMark > 100) {
            throw ApiException.badRequest("Pass mark must be between 0 and 100.");
        }

        // A new object every time, owned by the logged-in recruiter.
        Job job = new Job();
        job.setRecruiterId(recruiter.id());
        job.setTitle(title);
        job.setDescription(description);
        job.setRequiredSkills(skills);
        job.setPassMark(passMark);
        job.setStatus("OPEN");
        return jobRepository.save(job);
    }

    public Job setStatus(Integer jobId, String status, AuthUser recruiter) {
        String next = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!next.equals("OPEN") && !next.equals("CLOSED")) {
            throw ApiException.badRequest("Status must be OPEN or CLOSED.");
        }
        // Someone else's job looks exactly like a job that does not exist (404).
        Job job = jobRepository.findById(jobId)
                .filter(found -> found.getRecruiterId().equals(recruiter.id()))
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
