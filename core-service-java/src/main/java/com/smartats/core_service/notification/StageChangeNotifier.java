package com.smartats.core_service.notification;

import com.smartats.core_service.model.Application;
import com.smartats.core_service.model.Job;
import com.smartats.core_service.model.User;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a stage change into queued notifications (the outbox). It only writes rows: delivery is
 * {@link OutboxDispatcher}'s job, so a slow or broken mail server never slows a recruiter down.
 */
@Component
public class StageChangeNotifier {

    /** Stages the candidate hears about by email. SCREENING is an internal step. */
    static final Set<String> EMAILED_STAGES = Set.of("INTERVIEW", "OFFER", "REJECTED");

    private final OutboxRepository outbox;
    private final JsonMapper json;
    private final Clock clock;
    private final boolean emailEnabled;
    private final boolean webhookEnabled;
    private final Duration rejectionNoticeDelay;

    public StageChangeNotifier(OutboxRepository outbox,
                               JsonMapper json,
                               Clock clock,
                               ObjectProvider<JavaMailSender> mailSender,
                               @Value("${app.notifications.webhook.url:}") String webhookUrl,
                               @Value("${app.candidate.rejection-notice-delay:48h}") Duration rejectionNoticeDelay) {
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
        this.emailEnabled = mailSender.getIfAvailable() != null; // a mail server is configured
        this.webhookEnabled = !webhookUrl.isBlank();
        this.rejectionNoticeDelay = rejectionNoticeDelay;
    }

    /** Call inside the stage change's transaction: the rows commit or roll back with it. */
    public void stageChanged(Application app, String fromStage, Job job, User candidate) {
        LocalDateTime now = LocalDateTime.now(clock);
        String toStage = app.getStage();
        String jobTitle = job == null ? "" : job.getTitle();

        if (emailEnabled && EMAILED_STAGES.contains(toStage) && candidate != null) {
            Map<String, Object> email = new LinkedHashMap<>();
            email.put("eventId", UUID.randomUUID().toString());
            email.put("toStage", toStage);
            email.put("jobTitle", jobTitle);
            email.put("candidateName", candidate.getFullName());
            email.put("candidateEmail", candidate.getEmail());
            // Same rule as the portal: a rejection is only told after the notice delay.
            LocalDateTime sendAt = "REJECTED".equals(toStage) ? now.plus(rejectionNoticeDelay) : now;
            outbox.add(OutboxEvent.EMAIL, app.getId(), json.writeValueAsString(email), sendAt, now);
        }

        if (webhookEnabled) {
            // For another system, not a person: ids and stages only, no name or email (least privilege).
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("applicationId", app.getId());
            data.put("jobId", app.getJobId());
            data.put("jobTitle", jobTitle);
            data.put("fromStage", fromStage);
            data.put("toStage", toStage);
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("id", UUID.randomUUID().toString());
            event.put("type", "application.stage_changed");
            event.put("occurredAt", Instant.now(clock).toString());
            event.put("data", data);
            outbox.add(OutboxEvent.WEBHOOK, app.getId(), json.writeValueAsString(event), now, now);
        }
    }

    /** An automatic rejection was overruled: its email, if not sent yet, must never go out. */
    public void rejectionWithdrawn(int applicationId) {
        outbox.cancelPendingRejection(applicationId);
    }

    public boolean emailEnabled() {
        return emailEnabled;
    }

    public boolean webhookEnabled() {
        return webhookEnabled;
    }
}
