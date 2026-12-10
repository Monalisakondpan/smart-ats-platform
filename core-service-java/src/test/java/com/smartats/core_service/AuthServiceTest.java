package com.smartats.core_service;

import com.smartats.core_service.dto.RegisterRequest;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.UserRepository;
import com.smartats.core_service.service.AuthService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AuthService with a fake (mock) database. No Postgres needed. */
class AuthServiceTest {

    private UserRepository users;
    private AuthService auth;
    private SimpleMeterRegistry registry; // an in-memory metrics store, so tests can read the counters
    // Cost 4 = fast for tests. The real app uses 10.
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        when(users.save(any(User.class))).thenAnswer(call -> call.getArgument(0)); // "save" returns what it got
        registry = new SimpleMeterRegistry();
        auth = new AuthService(users, encoder, new AtsMetrics(registry));
    }

    @Test
    void createRecruiterMakesARecruiterWithAHashedPassword() {
        User created = auth.createRecruiter("  Meera Iyer ", "Meera@SmartATS.com", "long-enough-pw");

        assertEquals("RECRUITER", created.getRole());
        assertEquals("Meera Iyer", created.getFullName());
        assertEquals("meera@smartats.com", created.getEmail());
        assertNotEquals("long-enough-pw", created.getPasswordHash()); // never stored as plain text
        assertTrue(encoder.matches("long-enough-pw", created.getPasswordHash()));
    }

    @Test
    void createRecruiterUsesTheSameRulesAsSignUp() {
        assertThrows(ApiException.class, () -> auth.createRecruiter("Meera", "meera@smartats.com", "short"));
        assertThrows(ApiException.class, () -> auth.createRecruiter("Meera", "not-an-email", "long-enough-pw"));
        verify(users, never()).save(any());
    }

    @Test
    void createRecruiterRefusesAnEmailThatIsAlreadyUsed() {
        when(users.existsByEmailIgnoreCase("rahul@example.com")).thenReturn(true);

        ApiException e = assertThrows(ApiException.class,
                () -> auth.createRecruiter("Rahul", "Rahul@Example.com", "long-enough-pw"));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        verify(users, never()).save(any());
    }

    @Test
    void publicSignUpAlwaysMakesACandidate() {
        User created = auth.register(new RegisterRequest("Asha Rao", "asha@example.com", "long-enough-pw"));
        assertEquals("CANDIDATE", created.getRole());
    }

    @Test
    void loginGivesTheSameAnswerForWrongEmailAndWrongPassword() {
        User priya = auth.createRecruiter("Priya", "priya@smartats.com", "correct-password");
        when(users.findByEmailIgnoreCase("priya@smartats.com")).thenReturn(Optional.of(priya));
        when(users.findByEmailIgnoreCase("nobody@smartats.com")).thenReturn(Optional.empty());

        ApiException wrongPassword = assertThrows(ApiException.class,
                () -> auth.login("priya@smartats.com", "wrong-password"));
        ApiException wrongEmail = assertThrows(ApiException.class,
                () -> auth.login("nobody@smartats.com", "correct-password"));

        assertEquals(HttpStatus.UNAUTHORIZED, wrongPassword.getStatus());
        assertEquals(wrongPassword.getMessage(), wrongEmail.getMessage()); // no hint which part was wrong
        assertEquals(priya, auth.login("priya@smartats.com", "correct-password"));
    }

    @Test
    void everyLoginIsCountedAsSuccessOrFailure() {
        User priya = auth.createRecruiter("Priya", "priya@smartats.com", "correct-password");
        when(users.findByEmailIgnoreCase("priya@smartats.com")).thenReturn(Optional.of(priya));

        assertThrows(ApiException.class, () -> auth.login("priya@smartats.com", "wrong-password"));
        assertThrows(ApiException.class, () -> auth.login("nobody@smartats.com", "whatever-password"));
        auth.login("priya@smartats.com", "correct-password");

        assertEquals(2.0, registry.get("ats.logins").tag("outcome", "failure").counter().count());
        assertEquals(1.0, registry.get("ats.logins").tag("outcome", "success").counter().count());
    }
}
