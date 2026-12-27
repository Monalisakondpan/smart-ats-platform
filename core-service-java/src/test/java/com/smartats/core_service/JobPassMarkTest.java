package com.smartats.core_service;

import com.smartats.core_service.dto.CreateJobRequest;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.repository.JobRepository;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.service.JobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The ATS pass mark a recruiter sets when posting a job. */
class JobPassMarkTest {

    static final AuthUser RECRUITER = new AuthUser(1, "Recruiter", "recruiter@example.com", "RECRUITER");

    JobService service;

    @BeforeEach
    void setUp() {
        JobRepository jobs = mock(JobRepository.class);
        when(jobs.save(any(Job.class))).thenAnswer(call -> call.getArgument(0));
        service = new JobService(jobs);
    }

    private Job post(Integer passMark) {
        return service.createJob(new CreateJobRequest("Backend Engineer", "Build APIs", List.of("Java"), passMark),
                RECRUITER);
    }

    @Test
    void aJobPostedWithoutAPassMarkGetsTheDefault() {
        assertEquals(Job.DEFAULT_PASS_MARK, post(null).getPassMark());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 45, 100})
    void anyPassMarkFromZeroToAHundredIsKept(int passMark) {
        assertEquals(passMark, post(passMark).getPassMark());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 101, 1000})
    void aPassMarkOutsideZeroToAHundredIsRefused(int passMark) {
        ApiException e = assertThrows(ApiException.class, () -> post(passMark));
        assertEquals("Pass mark must be between 0 and 100.", e.getMessage());
    }
}
