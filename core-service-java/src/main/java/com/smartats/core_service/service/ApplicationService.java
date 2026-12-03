package com.smartats.core_service.service;

import com.smartats.core_service.config.RabbitMQConfig;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.model.User;
import com.smartats.core_service.repository.ApplicationRepository;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ApplicationService.class);

    private final ApplicationRepository applicationRepository;
    private final JobRepository jobRepository;
    private final UserRepository userRepository;
    private final RabbitTemplate rabbitTemplate;

    // Shared folder so both Java and Python can read uploaded PDFs
    private final Path uploadDir;

    public ApplicationService(ApplicationRepository applicationRepository,
                              JobRepository jobRepository,
                              UserRepository userRepository,
                              RabbitTemplate rabbitTemplate,
                              @Value("${app.upload-dir}") String uploadDirPath) throws IOException {
        this.applicationRepository = applicationRepository;
        this.jobRepository = jobRepository;
        this.userRepository = userRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.uploadDir = Paths.get(uploadDirPath).toAbsolutePath().normalize();
        Files.createDirectories(this.uploadDir);
    }

    public ApplicationResponse submitApplication(Integer jobId, Integer candidateId, MultipartFile resumeFile)
            throws IOException {
        if (jobId == null || candidateId == null) {
            throw ApiException.badRequest("jobId and candidateId are required.");
        }

        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> ApiException.notFound("Job not found."));
        if (!"OPEN".equals(job.getStatus())) {
            throw ApiException.conflict("This job is closed.");
        }
        User candidate = userRepository.findById(candidateId)
                .filter(user -> "CANDIDATE".equals(user.getRole()))
                .orElseThrow(() -> ApiException.notFound("Candidate not found."));
        if (applicationRepository.existsByJobIdAndCandidateId(jobId, candidateId)) {
            throw ApiException.conflict("You have already applied to this job.");
        }
        requirePdf(resumeFile);

        // 1. Save the PDF under a name WE choose. The uploaded file name is never used,
        //    so it cannot point outside the uploads folder.
        String storedName = UUID.randomUUID() + ".pdf";
        Path targetPath = uploadDir.resolve(storedName).normalize();
        if (!targetPath.startsWith(uploadDir)) {
            throw ApiException.badRequest("Invalid upload path.");
        }
        try (InputStream in = resumeFile.getInputStream()) {
            Files.copy(in, targetPath);
        }

        // 2. Save the record. If this fails, remove the file so nothing is left behind.
        Application saved;
        try {
            Application app = new Application();
            app.setJobId(jobId);
            app.setCandidateId(candidateId);
            app.setResumeFilePath(storedName);
            app.setStage("APPLIED");
            saved = applicationRepository.save(app);
        } catch (RuntimeException e) {
            Files.deleteIfExists(targetPath);
            throw e;
        }

        // 3. Ask Python to score it. If the queue is down, mark FAILED so it is visible, not stuck.
        try {
            Map<String, Object> message = Map.of(
                    "applicationId", saved.getId(),
                    "jobId", saved.getJobId(),
                    "resumeFileName", storedName
            );
            rabbitTemplate.convertAndSend(RabbitMQConfig.RESUME_QUEUE, message);
        } catch (AmqpException e) {
            log.error("Could not queue application {} for scoring", saved.getId(), e);
            saved.setParseStatus("FAILED");
            saved = applicationRepository.save(saved);
        }

        return toResponse(saved, candidate);
    }

    public ApplicationResponse updateStage(Integer applicationId, String nextStage) {
        Application app = applicationRepository.findById(applicationId)
                .orElseThrow(() -> ApiException.notFound("Application not found."));

        String target = StageRules.requireValidTransition(app.getStage(), nextStage);
        app.setStage(target);
        Application saved = applicationRepository.save(app);

        User candidate = userRepository.findById(saved.getCandidateId()).orElse(null);
        return toResponse(saved, candidate);
    }

    public List<ApplicationResponse> getRankedCandidatesForJob(Integer jobId) {
        List<Application> applications =
                applicationRepository.findByJobIdOrderByMatchScoreDescAppliedAtAsc(jobId);

        Set<Integer> candidateIds = applications.stream()
                .map(Application::getCandidateId)
                .collect(Collectors.toSet());
        Map<Integer, User> usersById = new HashMap<>();
        for (User user : userRepository.findAllById(candidateIds)) {
            usersById.put(user.getId(), user);
        }

        List<ApplicationResponse> result = new ArrayList<>();
        for (Application app : applications) {
            result.add(toResponse(app, usersById.get(app.getCandidateId())));
        }
        return result;
    }

    /** Full path of a resume, only if it really sits inside the uploads folder. */
    public Path getResumePath(Integer applicationId) {
        Application app = applicationRepository.findById(applicationId)
                .orElseThrow(() -> ApiException.notFound("Application not found."));
        Path path = uploadDir.resolve(app.getResumeFilePath()).normalize();
        if (!path.startsWith(uploadDir) || !Files.isRegularFile(path)) {
            throw ApiException.notFound("Resume file not found.");
        }
        return path;
    }

    // ---------------------------------------------------------------- helpers
    private static void requirePdf(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("Resume file is required.");
        }
        byte[] head;
        try (InputStream in = file.getInputStream()) {
            head = in.readNBytes(5);
        }
        // Real PDFs start with the five characters %PDF-
        boolean isPdf = head.length == 5
                && head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F' && head[4] == '-';
        if (!isPdf) {
            throw ApiException.badRequest("Only PDF files are allowed.");
        }
    }

    private static ApplicationResponse toResponse(Application app, User candidate) {
        List<String> skills = app.getExtractedSkills() == null
                ? new ArrayList<>()
                : new ArrayList<>(app.getExtractedSkills());
        return new ApplicationResponse(
                app.getId(),
                app.getJobId(),
                app.getCandidateId(),
                candidate == null ? null : candidate.getFullName(),
                candidate == null ? null : candidate.getEmail(),
                app.getStage(),
                app.getParseStatus(),
                app.getMatchScore(),
                skills,
                app.getAppliedAt()
        );
    }
}