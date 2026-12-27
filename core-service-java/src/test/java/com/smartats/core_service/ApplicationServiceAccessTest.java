package com.smartats.core_service;

import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.dto.MyApplicationResponse;
import com.smartats.core_service.dto.PageResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.model.User;
import com.smartats.core_service.notification.StageChangeNotifier;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.ApplicationRepository;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.repository.UserRepository;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.ApplicationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WHO may do WHAT with applications (fixes 1-4 of Phase 1).
 * If anyone removes an ownership check, one of these fails.
 *
 * The cast:
 *   Priya  (recruiter #1) owns job #10
 *   Arjun  (recruiter #6) owns nothing here
 *   Rahul  (candidate #2) applied to job #10 -> application #100
 *   Neha   (candidate #3) applied to nothing
 */
class ApplicationServiceAccessTest {

    static final AuthUser PRIYA = new AuthUser(1, "Priya Sharma", "recruiter@smartats.com", "RECRUITER");
    static final AuthUser ARJUN = new AuthUser(6, "Arjun Mehta", "recruiter2@smartats.com", "RECRUITER");
    static final AuthUser RAHUL = new AuthUser(2, "Rahul Verma", "rahul@example.com", "CANDIDATE");
    static final AuthUser NEHA = new AuthUser(3, "Neha", "neha@example.com", "CANDIDATE");

    /** "Now" for every test: a fixed clock, so time rules are tested without waiting. */
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);
    static final Clock CLOCK = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    static final Duration NOTICE_DELAY = Duration.ofHours(48);

    @TempDir
    Path uploads;

    ApplicationRepository applications;
    JobRepository jobs;
    UserRepository users;
    RabbitTemplate rabbit;
    SimpleMeterRegistry registry; // in-memory metrics, so tests can read the counters
    ApplicationService service;
    StageChangeNotifier notifier;

    @BeforeEach
    void setUp() throws Exception {
        applications = mock(ApplicationRepository.class);
        jobs = mock(JobRepository.class);
        users = mock(UserRepository.class);
        rabbit = mock(RabbitTemplate.class);
        registry = new SimpleMeterRegistry();
        notifier = mock(StageChangeNotifier.class);
        service = new ApplicationService(applications, jobs, users, rabbit, new AtsMetrics(registry), notifier,
                uploads.toString(), CLOCK, NOTICE_DELAY);

        Job job = new Job();
        job.setId(10);
        job.setRecruiterId(PRIYA.id());
        job.setTitle("Backend Software Engineer");
        job.setStatus("OPEN");
        when(jobs.findById(10)).thenReturn(Optional.of(job));
        when(jobs.findAllById(any())).thenReturn(List.of(job));

        Application rahulsApp = new Application();
        rahulsApp.setId(100);
        rahulsApp.setJobId(10);
        rahulsApp.setCandidateId(RAHUL.id());
        rahulsApp.setResumeFilePath("rahul.pdf");
        rahulsApp.setStage("SCREENING");
        when(applications.findById(100)).thenReturn(Optional.of(rahulsApp));
        // Any other job or candidate: an empty page. Rahul and job 10: his one application.
        when(applications.findByJobId(anyInt(), any(Pageable.class))).thenAnswer(call -> Page.empty(call.getArgument(1)));
        when(applications.findByCandidateId(anyInt(), any(Pageable.class))).thenAnswer(call -> Page.empty(call.getArgument(1)));
        when(applications.findByJobId(eq(10), any(Pageable.class)))
                .thenAnswer(call -> new PageImpl<>(List.of(rahulsApp), call.getArgument(1), 1));
        when(applications.findByCandidateId(eq(RAHUL.id()), any(Pageable.class)))
                .thenAnswer(call -> new PageImpl<>(List.of(rahulsApp), call.getArgument(1), 1));
        when(applications.save(any(Application.class))).thenAnswer(call -> {
            Application saved = call.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(101);
            }
            return saved;
        });
        Files.writeString(uploads.resolve("rahul.pdf"), "%PDF-1.4 test");

        // User has no setId() (the database assigns ids), so a mock plays a saved user.
        User rahul = mock(User.class);
        when(rahul.getId()).thenReturn(RAHUL.id());
        when(rahul.getFullName()).thenReturn(RAHUL.fullName());
        when(rahul.getEmail()).thenReturn(RAHUL.email());
        when(rahul.getRole()).thenReturn("CANDIDATE");
        when(users.findById(RAHUL.id())).thenReturn(Optional.of(rahul));
        when(users.findAllById(any())).thenReturn(List.of(rahul));
    }

    /** Asserts a 404, the answer for "not yours" AND "does not exist", so nobody can probe ids. */
    static void assertNotFound(Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
    }

    static void assertForbidden(Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
    }

    // ------------------------------------------------------------ fix 1: resume download
    @Nested
    class ResumeDownload {

        @Test
        void theCandidateWhoAppliedCanOpenIt() {
            assertEquals(uploads.resolve("rahul.pdf").toAbsolutePath().normalize(),
                    service.getResumePath(100, RAHUL));
        }

        @Test
        void theRecruiterWhoOwnsTheJobCanOpenIt() {
            assertEquals(uploads.resolve("rahul.pdf").toAbsolutePath().normalize(),
                    service.getResumePath(100, PRIYA));
        }

        @Test
        void anotherCandidateCannot() {
            assertNotFound(() -> service.getResumePath(100, NEHA));
        }

        @Test
        void anotherRecruiterCannot() {
            assertNotFound(() -> service.getResumePath(100, ARJUN));
        }

        @Test
        void nobodyLoggedInCannot() {
            assertNotFound(() -> service.getResumePath(100, null));
        }

        @Test
        void notYoursLooksExactlyLikeDoesNotExist() {
            ApiException notYours = assertThrows(ApiException.class, () -> service.getResumePath(100, NEHA));
            ApiException missing = assertThrows(ApiException.class, () -> service.getResumePath(999, NEHA));
            assertEquals(missing.getStatus(), notYours.getStatus());
            assertEquals(missing.getMessage(), notYours.getMessage());
        }
    }

    // ------------------------------------------------------------ fix 2: applying
    @Nested
    class Applying {

        final MockMultipartFile pdf =
                new MockMultipartFile("resume", "cv.pdf", "application/pdf", "%PDF-1.4 resume".getBytes());

        @Test
        void theApplicationIsAlwaysSavedAsTheLoggedInCandidate() throws Exception {
            when(users.findById(NEHA.id())).thenReturn(Optional.of(candidateUser()));

            service.submitApplication(10, NEHA, pdf);

            ArgumentCaptor<Application> saved = ArgumentCaptor.forClass(Application.class);
            verify(applications).save(saved.capture());
            assertEquals(NEHA.id(), saved.getValue().getCandidateId());
            verify(rabbit).convertAndSend(anyString(), any(Object.class), any(MessagePostProcessor.class)); // sent for scoring
            assertEquals(1.0, registry.get("ats.applications.submitted").counter().count());
            assertEquals(0.0, registry.get("ats.applications.queue.failures").counter().count());
        }

        @Test
        void whenTheQueueIsDownTheApplicationIsKeptMarkedFailedAndCounted() throws Exception {
            when(users.findById(NEHA.id())).thenReturn(Optional.of(candidateUser()));
            doThrow(new AmqpConnectException(new java.net.ConnectException("queue down")))
                    .when(rabbit).convertAndSend(anyString(), any(Object.class), any(MessagePostProcessor.class));

            ApplicationResponse response = service.submitApplication(10, NEHA, pdf);

            assertEquals("FAILED", response.parseStatus()); // visible to the recruiter, not silently stuck
            assertEquals(1.0, registry.get("ats.applications.queue.failures").counter().count());
        }

        @Test
        void aRecruiterCannotApply() {
            assertForbidden(() -> service.submitApplication(10, PRIYA, pdf));
            verify(applications, never()).save(any());
        }

        @Test
        void nobodyLoggedInCannotApply() {
            assertForbidden(() -> service.submitApplication(10, null, pdf));
            verify(applications, never()).save(any());
        }

        @Test
        void aFileThatIsNotAPdfIsRejectedAndNothingIsStored() throws Exception {
            when(users.findById(NEHA.id())).thenReturn(Optional.of(candidateUser()));
            MockMultipartFile fake = new MockMultipartFile("resume", "cv.pdf", "application/pdf", "hello".getBytes());

            ApiException e = assertThrows(ApiException.class, () -> service.submitApplication(10, NEHA, fake));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
            verify(applications, never()).save(any());
            try (var files = Files.list(uploads)) {
                assertEquals(1, files.count()); // only rahul.pdf from setUp
            }
        }

        private User candidateUser() {
            User u = new User();
            u.setFullName(NEHA.fullName());
            u.setEmail(NEHA.email());
            u.setRole("CANDIDATE");
            return u;
        }
    }

    // ------------------------------------------------------------ fix 3: recruiter ownership
    @Nested
    class RecruiterOwnership {

        @Test
        void theOwnerSeesTheCandidates() {
            List<ApplicationResponse> list = service.getRankedCandidatesForJob(10, PRIYA, 0, 20).items();
            assertEquals(1, list.size());
            assertEquals("Rahul Verma", list.get(0).candidateName());
        }

        @Test
        void theOwnerSeesWhyEachResumeScoredAsItDid() {
            applications.findById(100).orElseThrow().setScoreBreakdown(ScoreBreakdownsTest.STORED);

            ApplicationResponse rahul = service.getRankedCandidatesForJob(10, PRIYA, 0, 20).items().get(0);

            assertEquals(List.of("PostgreSQL"), rahul.scoreBreakdown().required().missing());
            assertEquals(List.of("Docker"), rahul.scoreBreakdown().description().matched());
        }

        @Test
        void aResumeScoredBeforeBreakdownsExistedHasNone() {
            assertEquals(null, service.getRankedCandidatesForJob(10, PRIYA, 0, 20).items().get(0).scoreBreakdown());
        }

        @Test
        void anotherRecruiterGets404AndNoDataIsEvenLoaded() {
            assertNotFound(() -> service.getRankedCandidatesForJob(10, ARJUN, 0, 20));
            verify(applications, never()).findByJobId(anyInt(), any(Pageable.class));
        }

        @Test
        void aCandidateWhoseIdEqualsTheRecruiterIdIsStillNotTheOwner() {
            // Candidate #1 has the same number as Priya (#1). The role check must stop this.
            AuthUser candidateOne = new AuthUser(1, "Lookalike", "l@example.com", "CANDIDATE");
            assertNotFound(() -> service.getRankedCandidatesForJob(10, candidateOne, 0, 20));
        }

        @Test
        void theOwnerCanMoveAStage() {
            ApplicationResponse moved = service.updateStage(100, "INTERVIEW", PRIYA);
            assertEquals("INTERVIEW", moved.stage());
            assertEquals(1.0, registry.get("ats.stage.changes").tag("to", "INTERVIEW").counter().count());
        }

        @Test
        void anotherRecruiterCannotMoveAStageAndNothingIsSaved() {
            assertNotFound(() -> service.updateStage(100, "REJECTED", ARJUN));
            verify(applications, never()).save(any());
            verify(notifier, never()).stageChanged(any(), any(), any(), any()); // nobody is told anything
            assertEquals(0.0, registry.get("ats.stage.changes").tag("to", "REJECTED").counter().count()); // not counted
        }

        @Test
        void theOwnerStillCannotSkipStages() {
            ApiException e = assertThrows(ApiException.class, () -> service.updateStage(100, "OFFER", PRIYA));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatus()); // SCREENING -> OFFER skips INTERVIEW
            verify(notifier, never()).stageChanged(any(), any(), any(), any());
        }

        @Test
        void aStageChangeQueuesItsNotificationsWithTheStageBefore() {
            service.updateStage(100, "INTERVIEW", PRIYA);
            ArgumentCaptor<Application> saved = ArgumentCaptor.forClass(Application.class);
            verify(notifier).stageChanged(saved.capture(), eq("SCREENING"), any(Job.class), any());
            assertEquals("INTERVIEW", saved.getValue().getStage());
        }
    }

    // ------------------------------------------------------------ fix 4: my applications
    @Nested
    class MyApplications {

        @Test
        void aCandidateGetsOnlyTheirOwnWithTheJobTitle() {
            List<MyApplicationResponse> mine = service.getMyApplications(RAHUL, 0, 20).items();

            verify(applications).findByCandidateId(eq(RAHUL.id()), any(Pageable.class));
            assertEquals(1, mine.size());
            assertEquals("Backend Software Engineer", mine.get(0).jobTitle());
            assertEquals("SCREENING", mine.get(0).stage());
        }

        @Test
        void anotherCandidateSeesNothingOfRahuls() {
            assertEquals(List.of(), service.getMyApplications(NEHA, 0, 20).items());
            verify(applications, never()).findByCandidateId(eq(RAHUL.id()), any(Pageable.class));
        }

        @Test
        void aRecruiterHasNoApplications() {
            assertForbidden(() -> service.getMyApplications(PRIYA, 0, 20));
        }
    }

    // ------------------------------------------------------------ delayed rejection notice
    @Nested
    class RejectionNotice {

        /** Rahul's application (#100), as if its stage changed from previous to stage this long ago. */
        private void rahulsApplication(String previous, String stage, Duration ago) {
            Application app = applications.findById(100).orElseThrow();
            app.setPreviousStage(previous);
            app.setStage(stage);
            app.setStageChangedAt(NOW.minus(ago));
        }

        private String whatRahulSees() {
            return service.getMyApplications(RAHUL, 0, 20).items().get(0).stage();
        }

        @Test
        void rightAfterARejectionTheCandidateStillSeesTheStageBefore() {
            rahulsApplication("SCREENING", "REJECTED", Duration.ofHours(1));
            assertEquals("SCREENING", whatRahulSees());
        }

        @Test
        void afterTheDelayTheRejectionIsShown() {
            rahulsApplication("SCREENING", "REJECTED", NOTICE_DELAY);
            assertEquals("REJECTED", whatRahulSees()); // exactly at the delay: shown
            rahulsApplication("SCREENING", "REJECTED", NOTICE_DELAY.minusSeconds(1));
            assertEquals("SCREENING", whatRahulSees()); // one second before: not yet
        }

        @Test
        void goodNewsIsShownAtOnce() {
            rahulsApplication("SCREENING", "INTERVIEW", Duration.ZERO);
            assertEquals("INTERVIEW", whatRahulSees());
        }

        @Test
        void rejectingRecordsTheStageBeforeAndTellsTheRecruiterWhenTheCandidateWillSeeIt() {
            ApplicationResponse rejected = service.updateStage(100, "REJECTED", PRIYA);

            assertEquals("REJECTED", rejected.stage()); // the recruiter sees their decision at once
            assertEquals(NOW.plus(NOTICE_DELAY).toInstant(ZoneOffset.UTC), rejected.rejectionShownToCandidateAt());
            Application saved = applications.findById(100).orElseThrow();
            assertEquals("SCREENING", saved.getPreviousStage());
            assertEquals(NOW, saved.getStageChangedAt());
            assertEquals("SCREENING", whatRahulSees());
        }

        @Test
        void aRecruiterCanOverruleTheAtsAndTheRejectionEmailIsTakenBack() {
            rahulsApplication("APPLIED", "REJECTED", Duration.ofHours(1));
            applications.findById(100).orElseThrow().setAtsDecision("REJECTED");

            ApplicationResponse back = service.updateStage(100, "SCREENING", PRIYA);

            assertEquals("SCREENING", back.stage());
            assertEquals("OVERRIDDEN", back.atsDecision());
            verify(notifier).rejectionWithdrawn(100);
            assertEquals("SCREENING", whatRahulSees()); // the candidate never learns of the rejection
        }

        @Test
        void aRejectionARecruiterMadeCannotBeUndone() {
            rahulsApplication("SCREENING", "REJECTED", Duration.ofHours(1));

            assertThrows(ApiException.class, () -> service.updateStage(100, "SCREENING", PRIYA));
            verify(notifier, never()).rejectionWithdrawn(anyInt());
        }

        @Test
        void otherStagesCarryNoNoticeTime() {
            Instant none = service.updateStage(100, "INTERVIEW", PRIYA).rejectionShownToCandidateAt();
            assertEquals(null, none);
        }
    }

    // ------------------------------------------------------------ pagination
    @Nested
    class Pagination {

        @Test
        void theDatabaseIsAskedForOnePageInAFixedOrder() {
            service.getRankedCandidatesForJob(10, PRIYA, 2, 25);

            ArgumentCaptor<Pageable> asked = ArgumentCaptor.forClass(Pageable.class);
            verify(applications).findByJobId(eq(10), asked.capture());
            assertEquals(2, asked.getValue().getPageNumber());
            assertEquals(25, asked.getValue().getPageSize());
            // Ends with id: rows with the same score and time can never swap places between pages.
            assertEquals(Sort.by(Sort.Order.desc("matchScore"), Sort.Order.asc("appliedAt"), Sort.Order.asc("id")),
                    asked.getValue().getSort());
        }

        @Test
        void totalsComeBackWithThePage() {
            when(applications.findByJobId(eq(10), any(Pageable.class)))
                    .thenAnswer(call -> new PageImpl<>(List.of(), call.getArgument(1), 45));

            PageResponse<ApplicationResponse> page = service.getRankedCandidatesForJob(10, PRIYA, 0, 20);

            assertEquals(45, page.totalItems());
            assertEquals(3, page.totalPages()); // 20 + 20 + 5
            assertEquals(0, page.page());
            assertEquals(20, page.size());
        }

        @Test
        void badPageOrSizeIs400AndNothingIsLoaded() {
            for (int[] bad : new int[][] {{-1, 20}, {0, 0}, {0, 101}}) {
                ApiException e = assertThrows(ApiException.class,
                        () -> service.getRankedCandidatesForJob(10, PRIYA, bad[0], bad[1]));
                assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
            }
            verify(applications, never()).findByJobId(anyInt(), any(Pageable.class));
        }

        @Test
        void theLargestAllowedPageIs100() {
            assertEquals(100, service.getMyApplications(RAHUL, 0, 100).size());
        }
    }
}
