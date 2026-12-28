package com.smartats.core_service.notification;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Writes and sends the candidate's email for a queued stage change. Plain text, no tracking. */
@Component
public class EmailSender {

    private final JavaMailSender mail;
    private final String from;
    private final String portalUrl;

    public EmailSender(ObjectProvider<JavaMailSender> mail,
                       @Value("${app.notifications.email.from:Smart ATS <no-reply@smartats.local>}") String from,
                       @Value("${app.notifications.portal-url:http://localhost:5173}") String portalUrl) {
        this.mail = mail.getIfAvailable();
        this.from = from;
        this.portalUrl = portalUrl;
    }

    public void send(JsonNode payload) {
        if (mail == null) {
            throw new PermanentDeliveryException("No mail server configured.");
        }
        String to = payload.path("candidateEmail").asString("");
        if (to.isBlank() || to.contains("\n") || to.contains("\r")) {
            throw new PermanentDeliveryException("No usable email address.");
        }
        Email email = write(payload.path("toStage").asString(""),
                oneLine(payload.path("jobTitle").asString("")),
                oneLine(payload.path("candidateName").asString("")));

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(email.subject());
        message.setText(email.body());
        mail.send(message); // MailException (server down, timeout): the dispatcher retries later
    }

    record Email(String subject, String body) {
    }

    /** The forgot-password email. Sent straight away (not through the outbox: the link must not be stored). */
    public void sendPasswordReset(String to, String name, String link, long minutes) {
        if (mail == null) {
            throw new PermanentDeliveryException("No mail server configured.");
        }
        if (to == null || to.isBlank() || to.contains("\n") || to.contains("\r")) {
            throw new PermanentDeliveryException("No usable email address.");
        }
        Email email = writePasswordReset(oneLine(name == null ? "" : name), link, minutes);
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(email.subject());
        message.setText(email.body());
        mail.send(message);
    }

    Email writePasswordReset(String name, String link, long minutes) {
        return new Email("Reset your Smart ATS password",
                "Hello " + (name.isBlank() ? "there" : name) + ",\n\n"
                        + "Someone asked to reset the password of your Smart ATS account. To choose a new one, "
                        + "open this link:\n\n" + link + "\n\n"
                        + "The link works once, for " + minutes + " minutes. Resetting your password logs you out "
                        + "everywhere.\n\nIf you did not ask for this, ignore this email: your password stays "
                        + "the same.\n\nSmart ATS\n");
    }

    /** The wording for each stage. Package-private so tests can read it without a mail server. */
    Email write(String stage, String jobTitle, String name) {
        String hello = "Hello " + (name.isBlank() ? "there" : name) + ",\n\n";
        String sign = "\n\nYou can follow your application at " + portalUrl + "\n\nSmart ATS\n";
        return switch (stage) {
            case "INTERVIEW" -> new Email("Interview invitation: " + jobTitle,
                    hello + "Good news: you have been invited to interview for " + jobTitle + ".\n"
                            + "The recruiter will contact you with the details." + sign);
            case "OFFER" -> new Email("Offer: " + jobTitle,
                    hello + "Congratulations! We would like to make you an offer for " + jobTitle + ".\n"
                            + "The recruiter will contact you about the next steps." + sign);
            case "REJECTED" -> new Email("Your application for " + jobTitle,
                    hello + "Thank you for applying for " + jobTitle + " and for the time you put into it.\n"
                            + "After careful consideration, we have decided not to move forward with your "
                            + "application this time. We wish you every success." + sign);
            default -> throw new PermanentDeliveryException("No email for stage " + stage + ".");
        };
    }

    /** Names and titles come from users: no line breaks, so they cannot add mail headers or lines. */
    static String oneLine(String text) {
        return text.replaceAll("[\\r\\n\\t]+", " ").strip();
    }
}
