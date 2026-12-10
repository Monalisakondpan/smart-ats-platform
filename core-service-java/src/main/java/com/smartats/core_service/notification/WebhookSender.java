package com.smartats.core_service.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;

/**
 * POSTs a stage-change event to the configured URL, signed so the receiver can check it came from us:
 * X-SmartATS-Signature = "sha256=" + HMAC-SHA256(secret, timestamp + "." + body). The timestamp is in
 * X-SmartATS-Timestamp, so a receiver can also refuse old (replayed) messages. X-SmartATS-Event-Id lets
 * it ignore a repeat: delivery is at-least-once.
 */
@Component
public class WebhookSender {

    public static final String SIGNATURE_HEADER = "X-SmartATS-Signature";
    public static final String TIMESTAMP_HEADER = "X-SmartATS-Timestamp";
    public static final String EVENT_ID_HEADER = "X-SmartATS-Event-Id";

    private final String url;
    private final byte[] secret;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER) // never be sent somewhere else
            .build();

    public WebhookSender(@Value("${app.notifications.webhook.url:}") String url,
                         @Value("${app.notifications.webhook.secret:}") String secret,
                         Clock clock) {
        if (!url.isBlank() && secret.length() < 16) {
            // Refuse to start rather than send unsigned (or weakly signed) events.
            throw new IllegalStateException("WEBHOOK_SECRET must be at least 16 characters when WEBHOOK_URL is set.");
        }
        if (!url.isBlank() && !url.startsWith("https://") && !url.startsWith("http://")) {
            throw new IllegalStateException("WEBHOOK_URL must start with http:// or https://");
        }
        this.url = url;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.clock = clock;
    }

    public void send(String eventId, String body) throws IOException, InterruptedException {
        if (url.isBlank()) {
            throw new PermanentDeliveryException("No webhook URL configured.");
        }
        String timestamp = Long.toString(clock.instant().getEpochSecond());
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("User-Agent", "smart-ats-webhook/1.0")
                .header(EVENT_ID_HEADER, eventId)
                .header(TIMESTAMP_HEADER, timestamp)
                .header(SIGNATURE_HEADER, "sha256=" + sign(secret, timestamp + "." + body))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status >= 200 && status < 300) {
            return;
        }
        if (status == 429 || status >= 500) {
            throw new IOException("Webhook answered HTTP " + status + "."); // worth retrying
        }
        throw new PermanentDeliveryException("Webhook answered HTTP " + status + "."); // our request is wrong
    }

    /** HMAC-SHA256 as lowercase hex. Public so receivers (and tests) compute it the same way. */
    public static String sign(byte[] secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }
}
