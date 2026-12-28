package com.smartats.core_service;

import com.smartats.core_service.dto.ApplicationResponse;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.model.User;
import com.smartats.core_service.notification.EmailSender;
import com.smartats.core_service.notification.OutboxCleanup;
import com.smartats.core_service.notification.OutboxDispatcher;
import com.smartats.core_service.notification.OutboxEvent;
import com.smartats.core_service.notification.OutboxRepository;
import com.smartats.core_service.notification.PermanentDeliveryException;
import com.smartats.core_service.notification.StageChangeNotifier;
import com.smartats.core_service.notification.WebhookSender;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.service.CandidateCsv;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationsTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SECRET = "a-webhook-secret-of-32-characters";

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private static Application application(String stage) {
        Application app = new Application();
        app.setId(100);
        app.setJobId(10);
        app.setStage(stage);
        return app;
    }

    private static Job job() {
        Job job = new Job();
        job.setId(10);
        job.setTitle("Backend Engineer");
        return job;
    }

    private static User candidate() {
        User user = new User();
        user.setFullName("Rahul Verma");
        user.setEmail("rahul@example.com");
        return user;
    }

    // ------------------------------------------------------------------ what gets queued, and when
    @Nested
    class Queueing {

        OutboxRepository outbox = mock(OutboxRepository.class);

        StageChangeNotifier notifier(boolean email, String webhookUrl) {
            return new StageChangeNotifier(outbox, JSON, CLOCK, provider(email ? mock(JavaMailSender.class) : null),
                    webhookUrl, Duration.ofHours(48));
        }

        @Test
        void anInterviewQueuesAnEmailNowAndAWebhookNow() {
            notifier(true, "https://hr.example.com/hook").stageChanged(application("INTERVIEW"), "SCREENING", job(),
                    candidate());
            ArgumentCaptor<String> email = ArgumentCaptor.forClass(String.class);
            verify(outbox).add(eq(OutboxEvent.EMAIL), eq(100), email.capture(), eq(NOW), eq(NOW));
            JsonNode mail = JSON.readTree(email.getValue());
            assertThat(mail.path("candidateEmail").asString()).isEqualTo("rahul@example.com");
            assertThat(mail.path("toStage").asString()).isEqualTo("INTERVIEW");
            verify(outbox).add(eq(OutboxEvent.WEBHOOK), eq(100), anyString(), eq(NOW), eq(NOW));
        }

        @Test
        void aRejectionEmailWaitsForTheSameDelayAsThePortal() {
            notifier(true, "").stageChanged(application("REJECTED"), "INTERVIEW", job(), candidate());
            verify(outbox).add(eq(OutboxEvent.EMAIL), eq(100), anyString(), eq(NOW.plusHours(48)), eq(NOW));
        }

        @Test
        void screeningIsInternalSoNoEmail() {
            notifier(true, "").stageChanged(application("SCREENING"), "APPLIED", job(), candidate());
            verify(outbox, never()).add(any(), any(Integer.class), any(), any(), any());
        }

        @Test
        void theWebhookCarriesIdsAndStagesButNoNameOrEmail() {
            notifier(false, "https://hr.example.com/hook").stageChanged(application("OFFER"), "INTERVIEW", job(),
                    candidate());
            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(outbox).add(eq(OutboxEvent.WEBHOOK), eq(100), body.capture(), eq(NOW), eq(NOW));
            JsonNode event = JSON.readTree(body.getValue());
            assertThat(event.path("type").asString()).isEqualTo("application.stage_changed");
            assertThat(event.path("data").path("fromStage").asString()).isEqualTo("INTERVIEW");
            assertThat(event.path("data").path("toStage").asString()).isEqualTo("OFFER");
            assertThat(body.getValue()).doesNotContain("rahul@example.com").doesNotContain("Rahul Verma");
            verify(outbox, never()).add(eq(OutboxEvent.EMAIL), any(Integer.class), any(), any(), any()); // no mail server
        }

        @Test
        void nothingIsQueuedWhenNeitherChannelIsSetUp() {
            notifier(false, "").stageChanged(application("OFFER"), "INTERVIEW", job(), candidate());
            verify(outbox, never()).add(any(), any(Integer.class), any(), any(), any());
        }
    }

    // ------------------------------------------------------------------ delivery and retries
    @Nested
    class Delivery {

        OutboxRepository outbox = mock(OutboxRepository.class);
        EmailSender email = mock(EmailSender.class);
        WebhookSender webhook = mock(WebhookSender.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OutboxDispatcher dispatcher = new OutboxDispatcher(outbox, email, webhook, JSON, new AtsMetrics(registry), CLOCK);

        OutboxEvent emailEvent(int attempts) {
            return new OutboxEvent(1, OutboxEvent.EMAIL, 100, "{\"toStage\":\"OFFER\"}", attempts);
        }

        double count(String channel, String outcome) {
            return registry.get("ats.notifications").tag("channel", channel).tag("outcome", outcome).counter().count();
        }

        @Test
        void aDeliveredNotificationIsMarkedSentAndCounted() {
            when(outbox.claimDue(eq(NOW), eq(NOW.plusMinutes(5)), anyInt())).thenReturn(List.of(emailEvent(1)));
            dispatcher.deliverDue();
            verify(email).send(any());
            verify(outbox).markSent(1, NOW);
            assertThat(count("email", "sent")).isEqualTo(1);
        }

        @Test
        void aMailServerOutageIsRetriedLaterWithGrowingPauses() {
            doThrow(new MailSendException("connection refused")).when(email).send(any());
            when(outbox.claimDue(any(), any(), anyInt())).thenReturn(List.of(emailEvent(3)));
            dispatcher.deliverDue();
            verify(outbox).retryLater(eq(1L), eq(NOW.plusMinutes(2)), anyString()); // 3rd try failed: wait 2 min
            verify(outbox, never()).markFailed(anyLong(), anyString());
            assertThat(count("email", "retry")).isEqualTo(1);
        }

        @Test
        void afterTheLastTryItIsMarkedFailedAndCounted() {
            doThrow(new MailSendException("still down")).when(email).send(any());
            when(outbox.claimDue(any(), any(), anyInt())).thenReturn(List.of(emailEvent(8)));
            dispatcher.deliverDue();
            verify(outbox).markFailed(eq(1L), anyString());
            verify(outbox, never()).retryLater(anyLong(), any(), anyString());
            assertThat(count("email", "failed")).isEqualTo(1);
        }

        @Test
        void aPermanentFailureIsNotRetried() throws Exception {
            doThrow(new PermanentDeliveryException("Webhook answered HTTP 404.")).when(webhook).send(any(), any());
            when(outbox.claimDue(any(), any(), anyInt())).thenReturn(
                    List.of(new OutboxEvent(2, OutboxEvent.WEBHOOK, 100, "{\"id\":\"e-1\"}", 1)));
            dispatcher.deliverDue();
            verify(outbox).markFailed(2L, "Webhook answered HTTP 404.");
            assertThat(count("webhook", "failed")).isEqualTo(1);
        }

        @Test
        void theWebhookGetsTheStoredBodyAndItsEventId() throws Exception {
            String body = "{\"id\":\"e-7\",\"type\":\"application.stage_changed\"}";
            when(outbox.claimDue(any(), any(), anyInt())).thenReturn(
                    List.of(new OutboxEvent(3, OutboxEvent.WEBHOOK, 100, body, 1)));
            dispatcher.deliverDue();
            verify(webhook).send("e-7", body); // byte-for-byte what was queued, so the signature matches
        }
    }

    @Test
    void backoffDoublesFrom30SecondsUpToAnHour() {
        assertThat(List.of(1, 2, 3, 4, 8, 20).stream().map(OutboxDispatcher::backoff).toList())
                .containsExactly(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2),
                        Duration.ofMinutes(4), Duration.ofHours(1), Duration.ofHours(1));
    }

    @Test
    void theCleanupDeletesFinishedNotificationsOlderThanTheRetention() {
        OutboxRepository outbox = mock(OutboxRepository.class);
        when(outbox.deleteFinishedBefore(NOW.minusDays(30))).thenReturn(3);
        assertThat(new OutboxCleanup(outbox, CLOCK, Duration.ofDays(30)).deleteOldNotifications()).isEqualTo(3);
    }

    // ------------------------------------------------------------------ email
    @Test
    void theEmailHasTheRightWordingAndNoInjectedLines() {
        JavaMailSender mail = mock(JavaMailSender.class);
        EmailSender sender = new EmailSender(provider(mail), "Smart ATS <no-reply@smartats.local>",
                "http://localhost:5173");
        sender.send(JSON.readTree("""
                {"toStage":"INTERVIEW","jobTitle":"Backend\\r\\nBcc: everyone@example.com",
                 "candidateName":"Rahul","candidateEmail":"rahul@example.com"}"""));
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly("rahul@example.com");
        assertThat(sent.getValue().getSubject()).isEqualTo("Interview invitation: Backend Bcc: everyone@example.com")
                .doesNotContain("\n").doesNotContain("\r");
        assertThat(sent.getValue().getText()).startsWith("Hello Rahul,").contains("http://localhost:5173");
    }

    @Test
    void anAddressWithALineBreakIsRefusedForGood() {
        EmailSender sender = new EmailSender(provider(mock(JavaMailSender.class)), "x@y", "http://p");
        assertThatThrownBy(() -> sender.send(JSON.readTree(
                "{\"toStage\":\"OFFER\",\"candidateEmail\":\"a@b.com\\nBcc: c@d.com\"}")))
                .isInstanceOf(PermanentDeliveryException.class);
    }

    @Test
    void thePasswordResetEmailHasTheLinkTheTimeLimitAndWhatToDoIfItWasNotYou() {
        JavaMailSender mail = mock(JavaMailSender.class);
        EmailSender sender = new EmailSender(provider(mail), "x@y", "http://p");
        sender.sendPasswordReset("anika@example.com", "Anika\r\nBcc: x@y.com", "http://p/#reset=abc", 30);
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly("anika@example.com");
        assertThat(sent.getValue().getSubject()).isEqualTo("Reset your Smart ATS password");
        assertThat(sent.getValue().getText()).startsWith("Hello Anika Bcc: x@y.com,")
                .contains("http://p/#reset=abc", "30 minutes", "did not ask for this");
        // A name cannot add mail lines or headers.
        assertThatThrownBy(() -> sender.sendPasswordReset("a@b.com\nBcc: c@d.com", "x", "l", 30))
                .isInstanceOf(PermanentDeliveryException.class);
    }

    // ------------------------------------------------------------------ webhook, against a real HTTP server
    @Test
    void theWebhookIsSignedSoTheReceiverCanCheckIt() throws Exception {
        Map<String, String> got = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            got.put("body", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            got.put("signature", exchange.getRequestHeaders().getFirst(WebhookSender.SIGNATURE_HEADER));
            got.put("timestamp", exchange.getRequestHeaders().getFirst(WebhookSender.TIMESTAMP_HEADER));
            got.put("event", exchange.getRequestHeaders().getFirst(WebhookSender.EVENT_ID_HEADER));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
            new WebhookSender(url, SECRET, CLOCK).send("e-1", "{\"id\":\"e-1\"}");

            // What a receiver does: recompute the signature with the shared secret and compare.
            String expected = "sha256=" + WebhookSender.sign(SECRET.getBytes(StandardCharsets.UTF_8),
                    got.get("timestamp") + "." + got.get("body"));
            assertThat(got.get("signature")).isEqualTo(expected);
            assertThat(got.get("timestamp")).isEqualTo(Long.toString(CLOCK.instant().getEpochSecond()));
            assertThat(got.get("event")).isEqualTo("e-1");
            // A different secret (an attacker's guess) gives a different signature.
            assertThat(WebhookSender.sign("wrong-secret-wrong-secret".getBytes(StandardCharsets.UTF_8),
                    got.get("timestamp") + "." + got.get("body"))).isNotEqualTo(expected.substring(7));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void serverErrorsAreRetriedButClientErrorsAreNot() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/500", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.createContext("/302", exchange -> { // a redirect is not followed
            exchange.getResponseHeaders().add("Location", "http://169.254.169.254/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThatThrownBy(() -> new WebhookSender(base + "/500", SECRET, CLOCK).send("e", "{}"))
                    .isInstanceOf(IOException.class);
            assertThatThrownBy(() -> new WebhookSender(base + "/302", SECRET, CLOCK).send("e", "{}"))
                    .isInstanceOf(PermanentDeliveryException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aWebhookWithoutAProperSecretRefusesToStart() {
        assertThatThrownBy(() -> new WebhookSender("https://hr.example.com/hook", "short", CLOCK))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WebhookSender("file:///etc/passwd", SECRET, CLOCK))
                .isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------------------------ CSV
    @Test
    void csvQuotesWhatNeedsItAndDefusesFormulas() {
        ApplicationResponse app = new ApplicationResponse(1, 10, 2, "=HYPERLINK(\"http://evil\",\"Click\")",
                "o'neil@example.com", "INTERVIEW", "DONE", new BigDecimal("87.50"), List.of("Java", "Spring, Boot"),
                LocalDateTime.parse("2026-12-01T10:15:30.123"), null, null, null);
        assertThat(CandidateCsv.row(1, app)).isEqualTo(
                "1,\"'=HYPERLINK(\"\"http://evil\"\",\"\"Click\"\")\",o'neil@example.com,INTERVIEW,87.50,DONE,"
                        + "\"Java; Spring, Boot\",2026-12-01T10:15:30\r\n");
        ApplicationResponse plain = new ApplicationResponse(2, 10, 3, "-1+2", null, "APPLIED", "PENDING", null, null,
                null, null, null, null);
        assertThat(CandidateCsv.row(2, plain)).isEqualTo("2,'-1+2,,APPLIED,,PENDING,,\r\n");
    }
}
