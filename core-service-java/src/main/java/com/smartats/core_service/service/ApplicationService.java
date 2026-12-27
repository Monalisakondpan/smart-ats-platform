package com.smartats.core_service.service;

import com.smartats.core_service.config.RabbitMQConfig;
import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.MyApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.model.User;
import com.smartats.core_service.notification.StageChangeNotifier;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.observability.RequestIdFilter;
import com.smartats.core_service.repository.ApplicationRepository;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.repository.UserRepository;
import com.smartats.core_service.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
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

    /** Best score first; on a tie, whoever applied first; then id, so the order is the same on every page. */
    private static final Sort RANKING_ORDER =
            Sort.by(Sort.Order.desc("matchScore"), Sort.Order.asc("appliedAt"), Sort.Order.asc("id"));
    /** A candidate's own applications: newest first, id breaks ties. */
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("appliedAt"), Sort.Order.desc("id"));

    private final ApplicationRepository applicationRepository;
    private final JobRepository jobRepository;
    private final UserRepository userRepository;
    private final RabbitTemplate rabbitTemplate;
    private final AtsMetrics metrics;

    // Shared folder so both Java and Python can read uploaded PDFs
    private final Path uploadDir;
    private final Clock clock;
    private final StageChangeNotifier notifier;

    /** How long after a rejection the candidate starts to see it (see stageShownToCandidate). */
    private final Duration rejectionNoticeDelay;

    public ApplicationService(ApplicationRepository applicationRepository,
                              JobRepository jobRepository,
                              UserRepository userRepository,
                              RabbitTemplate rabbitTemplate,
                              AtsMetrics metrics,
                              StageChangeNotifier notifier,
                              @Value("${app.upload-dir}") String uploadDirPath,
                              Clock clock,
                              @Value("${app.candidate.rejection-notice-delay:48h}") Duration rejectionNoticeDelay)
            throws IOException {
        this.applicationRepository = applicationRepository;
        this.jobRepository = jobRepository;
        this.userRepository = userRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.metrics = metrics;
        this.notifier = notifier;
        this.uploadDir = Paths.get(uploadDirPath).toAbsolutePath().normalize();
        this.clock = clock;
        this.rejectionNoticeDelay = rejectionNoticeDelay;
        Files.createDirectories(this.uploadDir);
    }

    /** The candidate is ALWAYS the logged-in user. It is never taken from the request. */
    public ApplicationResponse submitApplication(Integer jobId, AuthUser user, MultipartFile resumeFile)
            throws IOException {
        if (jobId == null) {
            throw ApiException.badRequest("jobId is required.");
        }
        if (user == null || !user.isCandidate()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only candidates can apply for jobs.");
        }
        Integer candidateId = user.id();

        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> ApiException.notFound("Job not found."));
        if (!"OPEN".equals(job.getStatus())) {
            throw ApiException.conflict("This job is closed.");
        }
        User candidate = userRepository.findById(candidateId)
                .filter(found -> "CANDIDATE".equals(found.getRole()))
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
            app.setStageChangedAt(LocalDateTime.now(clock));
            saved = applicationRepository.save(app);
        } catch (RuntimeException e) {
            Files.deleteIfExists(targetPath);
            throw e;
        }
        metrics.applicationSubmitted();

        // 3. Ask Python to score it. If the queue is down, mark FAILED so it is visible, not stuck.
        try {
            Map<String, Object> message = Map.of(
                    "applicationId", saved.getId(),
                    "jobId", saved.getJobId(),
                    "resumeFileName", storedName
            );
            // The request ID travels WITH the message, so Python logs the same ID as Java.
            String requestId = MDC.get(RequestIdFilter.MDC_KEY);
            rabbitTemplate.convertAndSend(RabbitMQConfig.RESUME_QUEUE, message, amqp -> {
                if (requestId != null) {
                    amqp.getMessageProperties().setHeader(RabbitMQConfig.REQUEST_ID_HEADER, requestId);
                }
                return amqp;
            });
            log.info("Application {} for job {} queued for scoring", saved.getId(), saved.getJobId());
        } catch (AmqpException e) {
            log.error("Could not queue application {} for scoring", saved.getId(), e);
            metrics.queueFailure();
            saved.setParseStatus("FAILED");
            saved = applicationRepository.save(saved);
        }

        return toResponse(saved, candidate);
    }

    /** Only the recruiter who owns the job may move its applications. */
    @Transactional // the stage change and its queued notifications are saved together, or not at all
    public ApplicationResponse updateStage(Integer applicationId, String nextStage, AuthUser recruiter) {
        Application app = applicationRepository.findById(applicationId)
                .filter(found -> ownsJob(found.getJobId(), recruiter))
                .orElseThrow(() -> ApiException.notFound("Application not found."));

        boolean rejectedByAts = "REJECTED".equals(app.getAtsDecision());
        String target = StageRules.requireValidTransition(app.getStage(), nextStage, rejectedByAts);
        log.info("Application {} moved {} -> {}", app.getId(), app.getStage(), target);
        String fromStage = app.getStage();
        if (rejectedByAts && "REJECTED".equals(fromStage)) {
            // A recruiter overrules the ATS: record it, and take back the rejection email that
            // is still waiting out its notice delay, so the candidate never receives it.
            app.setAtsDecision("OVERRIDDEN");
            notifier.rejectionWithdrawn(app.getId());
        }
        app.setPreviousStage(fromStage);
        app.setStageChangedAt(LocalDateTime.now(clock));
        app.setStage(target);
        Application saved = applicationRepository.save(app);
        metrics.stageChanged(target);

        User candidate = userRepository.findById(saved.getCandidateId()).orElse(null);
        notifier.stageChanged(saved, fromStage, jobRepository.findById(saved.getJobId()).orElse(null), candidate);
        return toResponse(saved, candidate);
    }

    /** A candidate's own applications, newest first. Only ever their own: the id comes from the login. */
    public PageResponse<MyApplicationResponse> getMyApplications(AuthUser candidate, int page, int size) {
        if (candidate == null || !candidate.isCandidate()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only candidates have applications.");
        }
        Page<Application> applications = applicationRepository.findByCandidateId(
                candidate.id(), Paging.of(page, size, NEWEST_FIRST));

        // Load all the jobs in ONE query instead of one query per application.
        Set<Integer> jobIds = applications.stream()
                .map(Application::getJobId)
                .collect(Collectors.toSet());
        Map<Integer, Job> jobsById = new HashMap<>();
        for (Job job : jobRepository.findAllById(jobIds)) {
            jobsById.put(job.getId(), job);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<MyApplicationResponse> result = new ArrayList<>();
        for (Application app : applications) {
            Job job = jobsById.get(app.getJobId());
            result.add(new MyApplicationResponse(
                    app.getId(),
                    app.getJobId(),
                    job == null ? null : job.getTitle(),
                    job == null ? null : job.getStatus(),
                    stageShownToCandidate(app, now),
                    app.getAppliedAt()));
        }
        return PageResponse.of(applications, result);
    }

    /** Only the recruiter who owns the job may see who applied. */
    public PageResponse<ApplicationResponse> getRankedCandidatesForJob(Integer jobId, AuthUser recruiter,
                                                                        int page, int size) {
        if (!ownsJob(jobId, recruiter)) {
            throw ApiException.notFound("Job not found.");
        }
        Page<Application> applications =
                applicationRepository.findByJobId(jobId, Paging.of(page, size, RANKING_ORDER));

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
        return PageResponse.of(applications, result);
    }

    /**
     * Every candidate of one of my jobs as CSV, best match first (the same order and the same
     * ownership check as the dashboard). Read a page at a time, so a big job never loads at once.
     */
    public String exportCandidatesCsv(Integer jobId, AuthUser recruiter) {
        StringBuilder csv = new StringBuilder(CandidateCsv.HEADER);
        int rank = 0;
        for (int page = 0; ; page++) {
            PageResponse<ApplicationResponse> batch =
                    getRankedCandidatesForJob(jobId, recruiter, page, Paging.MAX_SIZE); // 404 if not mine
            for (ApplicationResponse app : batch.items()) {
                csv.append(CandidateCsv.row(++rank, app));
            }
            if (page + 1 >= batch.totalPages()) {
                return csv.toString();
            }
        }
    }

    /**
     * Full path of a resume, only if this user may see it and it really sits inside the uploads folder.
     * Allowed: the candidate who applied, or the recruiter who owns the job.
     */
    public Path getResumePath(Integer applicationId, AuthUser user) {
        Application app = applicationRepository.findById(applicationId)
                .filter(found -> canView(found, user))
                // Someone else's application looks exactly like one that does not exist (404).
                .orElseThrow(() -> ApiException.notFound("Application not found."));
        Path path = uploadDir.resolve(app.getResumeFilePath()).normalize();
        if (!path.startsWith(uploadDir) || !Files.isRegularFile(path)) {
            throw ApiException.notFound("Resume file not found.");
        }
        return path;
    }

    // ---------------------------------------------------------------- helpers
    /** The candidate who applied, or the recruiter who owns the job. Nobody else. */
    private boolean canView(Application app, AuthUser user) {
        if (user == null) {
            return false;
        }
        if (user.isCandidate()) {
            return app.getCandidateId().equals(user.id());
        }
        if (user.isRecruiter()) {
            return ownsJob(app.getJobId(), user);
        }
        return false;
    }

    /**
     * The application, if this recruiter owns its job. Anyone else gets the same 404 as for an
     * application that does not exist (no hint which ids are real).
     */
    public Application requireRecruiterAccess(Integer applicationId, AuthUser recruiter) {
        return applicationRepository.findById(applicationId)
                .filter(found -> ownsJob(found.getJobId(), recruiter))
                .orElseThrow(() -> ApiException.notFound("Application not found."));
    }

    /** True only for a logged-in recruiter who created this job. */
    private boolean ownsJob(Integer jobId, AuthUser recruiter) {
        if (jobId == null || recruiter == null || !recruiter.isRecruiter()) {
            return false;
        }
        return jobRepository.findById(jobId)
                .map(job -> job.getRecruiterId().equals(recruiter.id()))
                .orElse(false);
    }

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

    /**
     * The stage a CANDIDATE sees. Good news (interview, offer) shows at once. A rejection only shows
     * rejectionNoticeDelay after the recruiter's decision, so it does not arrive minutes after
     * applying; until then the candidate sees the stage before it. Worked out when they look, so no
     * scheduled job is needed, and the recruiter's decision is saved (and visible to them) at once.
     */
    String stageShownToCandidate(Application app, LocalDateTime now) {
        LocalDateTime shownFrom = rejectionShownFrom(app);
        if (shownFrom == null || !now.isBefore(shownFrom)) {
            return app.getStage();
        }
        return app.getPreviousStage() == null ? "APPLIED" : app.getPreviousStage();
    }

    /** When a rejection becomes visible to the candidate; null when the stage is not REJECTED. */
    private LocalDateTime rejectionShownFrom(Application app) {
        if (!"REJECTED".equals(app.getStage()) || app.getStageChangedAt() == null) {
            return null;
        }
        return app.getStageChangedAt().plus(rejectionNoticeDelay);
    }

    private ApplicationResponse toResponse(Application app, User candidate) {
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
                app.getAppliedAt(),
                toInstant(rejectionShownFrom(app)),
                app.getAtsDecision(),
                ScoreBreakdowns.parse(app.getScoreBreakdown())
        );
    }

    private Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.atZone(clock.getZone()).toInstant();
    }
}
