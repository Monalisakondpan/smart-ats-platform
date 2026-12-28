package com.smartats.core_service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartats.core_service.config.RabbitMQConfig;
import com.smartats.core_service.security.AuthCookies;
import com.smartats.core_service.service.AuthService;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.smartats.core_service.notification.WebhookSender;
import java.time.LocalDateTime;

/**
 * Integration tests: the whole Java service against a REAL Postgres and a REAL RabbitMQ.
 *
 * <p>Unit tests fake the database, so they cannot catch a wrong SQL query, a column that
 * does not match, or a database rule. Here Testcontainers starts both in Docker, Postgres
 * runs the same database/init.sql as production, the app starts on a random port, and
 * the tests call it over HTTP exactly like a browser: login cookie, CSRF header and all.
 * Everything is thrown away afterwards.
 *
 * <p>Seed data from init.sql: Priya (recruiter, id 1) owns job 1; password ChangeMe123!.
 * Every test makes its own new candidates, so the tests do not depend on each other's order.
 */
@SuppressWarnings("resource") // the @Testcontainers extension stops and closes the containers
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationFlowIT {

    private static final String SEED_PASSWORD = "ChangeMe123!";
    private static final String PRIYA = "recruiter@smartats.com";
    private static final int PRIYAS_JOB = 1;
    private static final byte[] PDF = "%PDF-1.4\n% test resume\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("smart_ats_db")
            .withCopyFileToContainer(MountableFile.forHostPath("../database/init.sql"),
                    "/docker-entrypoint-initdb.d/init.sql");

    @Container
    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-alpine");

    // A real mail server that keeps every email instead of sending it; its API shows what arrived.
    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.34.1")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/readyz").forPort(8025));

    // A stand-in for an HR system receiving our webhook: keeps every request (headers + body).
    private static final String WEBHOOK_SECRET = "integration-test-webhook-secret";
    private static final List<Map<String, String>> WEBHOOK_CALLS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final HttpServer WEBHOOK = startWebhookReceiver();

    private static final Path UPLOADS = createUploadDir();

    // A stand-in for the Python resume engine's /internal/embed: every question becomes [1, 0, 0, ...].
    // embeddingUp = false makes it answer 503, like a resume engine that is down.
    private static volatile boolean embeddingUp = true;
    private static final HttpServer EMBEDDINGS = startFakeEmbeddingService();

    // A stand-in for the LLM provider (Groq): answers with the scripted replies in order and keeps
    // every request it received, so a test can check exactly what was sent out.
    private static final ConcurrentLinkedDeque<String[]> LLM_REPLIES = new ConcurrentLinkedDeque<>(); // {status, body}
    private static final List<String> LLM_REQUESTS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<String> LLM_AUTH_HEADERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final HttpServer LLM = startFakeLlm();

    @DynamicPropertySource
    static void uploadDir(DynamicPropertyRegistry registry) {
        registry.add("app.upload-dir", UPLOADS::toString);
        // Every test logs in from the same address (this machine). Several fail logins on purpose,
        // so the per-address limit is raised here to keep tests from blocking each other.
        // The per-account limit stays at its real value (5); LoginRateLimiterTest covers both limits.
        registry.add("app.auth.login.max-failures-per-address", () -> "1000");
        registry.add("app.resume-engine.url", () -> "http://127.0.0.1:" + EMBEDDINGS.getAddress().getPort());
        registry.add("app.llm.base-url", () -> "http://127.0.0.1:" + LLM.getAddress().getPort() + "/v1");
        registry.add("app.llm.api-key", () -> "test-key");
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("app.notifications.webhook.url",
                () -> "http://127.0.0.1:" + WEBHOOK.getAddress().getPort() + "/hook");
        registry.add("app.notifications.webhook.secret", () -> WEBHOOK_SECRET);
        registry.add("app.notifications.poll-interval", () -> "200ms");
    }

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private AuthService authService;

    @Autowired
    private JsonMapper json;

    @Autowired
    private com.smartats.core_service.notification.OutboxCleanup outboxCleanup;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping endpoints;

    private final HttpClient http = HttpClient.newHttpClient();

    // ---------------------------------------------------------------- login

    @Test
    void seedRecruiterLogsInWithThePasswordPostgresHashed() throws Exception {
        // init.sql hashes with pgcrypto; Spring checks with BCryptPasswordEncoder. They must agree.
        Session priya = login(PRIYA, SEED_PASSWORD);

        HttpResponse<String> me = priya.get("/api/auth/me");
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("\"role\":\"RECRUITER\"");
    }

    @Test
    void wrongPasswordIsRefused() throws Exception {
        HttpResponse<String> res = send(postJson("/api/auth/login",
                "{\"email\":\"" + PRIYA + "\",\"password\":\"WrongPassword1\"}", null));
        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(res.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @Test
    void repeatedWrongPasswordsLockThatAccountForAWhile() throws Exception {
        String email = unique("guess") + "@example.com";
        assertThat(register("Guess Target", email).statusCode()).isEqualTo(201);
        String wrong = "{\"email\":\"" + email + "\",\"password\":\"WrongPassword1\"}";
        String right = "{\"email\":\"" + email + "\",\"password\":\"" + SEED_PASSWORD + "\"}";

        for (int i = 1; i <= 5; i++) {
            assertThat(send(postJson("/api/auth/login", wrong, null)).statusCode()).as("attempt %d", i).isEqualTo(401);
        }

        HttpResponse<String> blocked = send(postJson("/api/auth/login", wrong, null));
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).hasValueSatisfying(
                seconds -> assertThat(Long.parseLong(seconds)).isBetween(1L, 15L * 60));
        assertThat(blocked.body()).contains("Too many failed login attempts");

        // The point of the lock: while it lasts, even the right password does not get in.
        HttpResponse<String> rightButBlocked = send(postJson("/api/auth/login", right, null));
        assertThat(rightButBlocked.statusCode()).isEqualTo(429);
        assertThat(rightButBlocked.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @Test
    void logoutTellsTheBrowserToDeleteTheCookie() throws Exception {
        Session candidate = newCandidate();
        assertThat(candidate.cookie()).startsWith(AuthCookies.CANDIDATE + "=");
        // A request that does not name its site clears both cookies.
        HttpResponse<String> res = candidate.post("/api/auth/logout", "");
        assertThat(res.statusCode()).isEqualTo(204);
        assertThat(res.headers().allValues("Set-Cookie"))
                .anySatisfy(c -> assertThat(c).startsWith(AuthCookies.CANDIDATE + "=").contains("Max-Age=0"))
                .anySatisfy(c -> assertThat(c).startsWith(AuthCookies.RECRUITER + "=").contains("Max-Age=0"));
    }

    // ------------------------------------------------ one browser, two sites (separate logins)

    @Test
    void aCandidateAndARecruiterStayLoggedInSideBySideInOneBrowser() throws Exception {
        Session candidate = newCandidate();
        Session priya = login(PRIYA, SEED_PASSWORD);
        assertThat(priya.cookie()).startsWith(AuthCookies.RECRUITER + "=");
        String browser = candidate.cookie() + "; " + priya.cookie(); // what a browser holding both sends

        assertThat(idOf(send(fromSite("/api/auth/me", browser, "candidate")).body())).isEqualTo(candidate.userId());
        assertThat(idOf(send(fromSite("/api/auth/me", browser, "recruiter")).body())).isEqualTo(priya.userId());
        // A plain link (Open resume, Export CSV) sends no header: the recruiter cookie wins.
        assertThat(idOf(send(get("/api/auth/me", browser)).body())).isEqualTo(priya.userId());

        // Logging out on the portal removes only the candidate cookie.
        HttpResponse<String> out = send(fromSitePost("/api/auth/logout", browser, "candidate"));
        assertThat(out.statusCode()).isEqualTo(204);
        assertThat(out.headers().allValues("Set-Cookie")).singleElement()
                .satisfies(c -> assertThat(c).startsWith(AuthCookies.CANDIDATE + "="));
    }

    @Test
    void eachSiteLogsInOnlyItsOwnKindOfAccount() throws Exception {
        String email = unique("cand") + "@example.com";
        assertThat(register("Site Check", email).statusCode()).isEqualTo(201);

        HttpResponse<String> onDashboard = send(fromSiteLogin(email, "recruiter"));
        assertThat(onDashboard.statusCode()).isEqualTo(403);
        assertThat(onDashboard.body()).contains("Candidate Career Portal");
        assertThat(onDashboard.headers().firstValue("Set-Cookie")).isEmpty();

        HttpResponse<String> onPortal = send(fromSiteLogin(PRIYA, "candidate"));
        assertThat(onPortal.statusCode()).isEqualTo(403);
        assertThat(onPortal.body()).contains("Recruiter Dashboard");
        assertThat(onPortal.headers().firstValue("Set-Cookie")).isEmpty();

        assertThat(send(fromSiteLogin(email, "candidate")).statusCode()).isEqualTo(200);
        assertThat(send(fromSiteLogin(PRIYA, "recruiter")).statusCode()).isEqualTo(200);
    }

    // ------------------------------------------------------------------- forgot password

    @Test
    void forgotPasswordEmailsALinkThatSetsANewPasswordAndLogsOutEverySession() throws Exception {
        String email = unique("forgot") + "@example.com";
        HttpResponse<String> signup = register("Forgetful Candidate", email);
        Session old = new Session(cookieFrom(signup), idOf(signup.body()), this);
        assertThat(old.get("/api/auth/me").statusCode()).isEqualTo(200);

        HttpResponse<String> asked = askForReset(email);
        assertThat(asked.statusCode()).isEqualTo(202);
        String link = resetLinks(email, 1).getFirst();
        // Candidates go back to the portal; the secret is in the #fragment, which browsers never send to servers.
        assertThat(link).startsWith("http://localhost:5173/#reset=");
        String token = link.substring(link.indexOf("#reset=") + 7);

        // Only a hash of the secret is in the database.
        String stored = jdbc.queryForObject("SELECT t.token_hash FROM password_reset_tokens t JOIN users u "
                + "ON u.id = t.user_id WHERE u.email = ?", String.class, email);
        assertThat(stored).isNotEqualTo(token).hasSize(64).doesNotContain(token);

        String newPassword = randomPassword();
        assertThat(resetPassword(token, newPassword).statusCode()).isEqualTo(204);

        assertThat(old.get("/api/auth/me").statusCode()).as("old session after reset").isEqualTo(401);
        assertThat(send(postJson("/api/auth/login", "{\"email\":\"" + email + "\",\"password\":\""
                + SEED_PASSWORD + "\"}", null)).statusCode()).as("old password").isEqualTo(401);
        assertThat(login(email, newPassword).get("/api/auth/me").statusCode()).isEqualTo(200);

        HttpResponse<String> again = resetPassword(token, randomPassword());
        assertThat(again.statusCode()).as("the link works once").isEqualTo(400);
        assertThat(again.body()).contains("already used or expired");
    }

    @Test
    void forgotPasswordGivesTheSameAnswerWhetherOrNotTheAccountExists() throws Exception {
        String email = unique("known") + "@example.com";
        assertThat(register("Known", email).statusCode()).isEqualTo(201);
        HttpResponse<String> known = askForReset(email);
        HttpResponse<String> unknown = askForReset(unique("nobody") + "@example.com");
        assertThat(unknown.statusCode()).isEqualTo(known.statusCode()).isEqualTo(202);
        assertThat(unknown.body()).isEqualTo(known.body());
    }

    @Test
    void onlyTheNewestLinkWorksAndAccountsGetAtMostThreeLinksPerWindow() throws Exception {
        String email = unique("many") + "@example.com";
        assertThat(register("Many Links", email).statusCode()).isEqualTo(201);
        for (int i = 0; i < 5; i++) {
            assertThat(askForReset(email).statusCode()).isEqualTo(202);
        }
        List<String> links = resetLinks(email, 3);
        Thread.sleep(1500); // give a 4th email time to arrive, if one were (wrongly) sent
        assertThat(resetLinks(email, 3)).as("emails sent").hasSize(3);

        String newest = jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens t JOIN users u ON u.id = t.user_id "
                + "WHERE u.email = ? AND t.used_at IS NULL", String.class, email);
        assertThat(newest).as("links still usable").isEqualTo("1");
        int ok = 0;
        for (String link : links) {
            if (resetPassword(link.substring(link.indexOf("#reset=") + 7), randomPassword()).statusCode() == 204) {
                ok++;
            }
        }
        assertThat(ok).as("links that worked").isEqualTo(1);
    }

    @Test
    void anExpiredLinkOrAWeakPasswordIsRefusedAndAWeakPasswordDoesNotUseTheLink() throws Exception {
        String email = unique("expire") + "@example.com";
        assertThat(register("Expiring", email).statusCode()).isEqualTo(201);
        askForReset(email);
        String link = resetLinks(email, 1).getFirst();
        String token = link.substring(link.indexOf("#reset=") + 7);

        HttpResponse<String> weak = resetPassword(token, "short");
        assertThat(weak.statusCode()).isEqualTo(400);
        assertThat(weak.body()).contains("at least");

        jdbc.update("UPDATE password_reset_tokens SET expires_at = now() - interval '1 minute' "
                + "WHERE user_id = (SELECT id FROM users WHERE email = ?)", email);
        assertThat(resetPassword(token, randomPassword()).statusCode()).as("expired").isEqualTo(400);
        assertThat(resetPassword("not-a-real-token", randomPassword()).statusCode()).isEqualTo(400);
    }

    @Test
    void aRecruitersResetLinkOpensTheDashboard() throws Exception {
        String email = unique("rec") + "@smartats.com";
        authService.createRecruiter("Resetting Recruiter", email, SEED_PASSWORD);
        askForReset(email);
        assertThat(resetLinks(email, 1).getFirst()).startsWith("http://localhost:4200/#reset=");
    }

    @Test
    void aTokenInTheOtherKindOfCookieIsIgnored() throws Exception {
        Session priya = login(PRIYA, SEED_PASSWORD);
        String token = priya.cookie().substring(priya.cookie().indexOf('=') + 1);
        // A recruiter token pasted into the candidate cookie does not log anyone in.
        assertThat(send(fromSite("/api/auth/me", AuthCookies.CANDIDATE + "=" + token, "candidate")).statusCode())
                .isEqualTo(401);
    }

    @Test
    void anonymousCallersGet401() throws Exception {
        assertThat(send(get("/api/applications/mine", null)).statusCode()).isEqualTo(401);
        assertThat(send(get("/api/jobs/mine", null)).statusCode()).isEqualTo(401);
    }

    // ---------------------------------------------------------- API documentation

    @Test
    void theApiDocsListEveryRealEndpointWithASummary() throws Exception {
        HttpResponse<String> docs = send(get("/api/openapi", null)); // readable without logging in
        assertThat(docs.statusCode()).isEqualTo(200);
        JsonNode paths = json.readTree(docs.body()).get("paths");

        int checked = 0;
        for (RequestMappingInfo info : endpoints.getHandlerMethods().keySet()) {
            for (String path : info.getPatternValues()) {
                if (!path.startsWith("/api/") || path.startsWith("/api/openapi") || path.startsWith("/api/docs")) {
                    continue; // only our own API, not the docs pages themselves
                }
                for (var method : info.getMethodsCondition().getMethods()) {
                    String where = method + " " + path;
                    JsonNode operation = paths.path(path).path(method.name().toLowerCase());
                    assertThat(operation.isMissingNode()).as(where + " is in the docs").isFalse();
                    assertThat(operation.path("summary").asString("")).as(where + " has a summary").isNotBlank();
                    boolean changes = !method.name().equals("GET");
                    boolean documentsCsrfHeader = false;
                    for (JsonNode parameter : operation.path("parameters")) {
                        documentsCsrfHeader |= "X-Requested-With".equals(parameter.path("name").asString(""));
                    }
                    assertThat(documentsCsrfHeader).as(where + " documents the CSRF header").isEqualTo(changes);
                    checked++;
                }
            }
        }
        assertThat(checked).as("endpoints checked").isGreaterThanOrEqualTo(19);
        assertThat(paths.has("/actuator/health")).as("health stays off the public docs").isFalse();
    }

    @Test
    void theApiDocsPageIsServed() throws Exception {
        HttpClient followingRedirects = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpResponse<String> page = followingRedirects.send(get("/api/docs", null), HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).containsIgnoringCase("swagger-ui");
    }

    // ---------------------------------------------------------- privacy: "delete my data"

    @Test
    void aCandidateCanEraseTheirAccountAndNothingOfItIsLeftBehind() throws Exception {
        Session me = newCandidate();
        String myEmail = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, me.userId());
        Session priya = login(PRIYA, SEED_PASSWORD);
        int myApp = idOf(me.apply(PRIYAS_JOB, PDF, Map.of()).body());
        Path myFile = UPLOADS.resolve(jdbc.queryForObject(
                "SELECT resume_file_path FROM applications WHERE id = ?", String.class, myApp));

        // Everything that is made from an application: AI analysis, search passages and queue,
        // an AI suggestion, and notifications (the stage change writes an email and a webhook).
        jdbc.update("INSERT INTO ai_analyses (application_id) VALUES (?) ON CONFLICT DO NOTHING", myApp);
        jdbc.update("INSERT INTO search_index_queue (application_id) VALUES (?) ON CONFLICT DO NOTHING", myApp);
        addPassage(myApp, "Built payment services in Java.", 7);
        jdbc.update("INSERT INTO ai_suggestions (application_id, from_stage, to_stage, reason, model, requested_by, "
                + "created_at) VALUES (?, 'APPLIED', 'SCREENING', 'Looks promising.', 'm', ?, now())", myApp, priya.userId());
        for (String stage : List.of("SCREENING", "INTERVIEW")) { // the interview writes an email + webhooks
            assertThat(priya.patch("/api/applications/" + myApp + "/stage", "{\"stage\":\"" + stage + "\"}")
                    .statusCode()).isEqualTo(200);
        }
        assertThat(Files.exists(myFile)).isTrue();

        // Someone else's data must survive.
        Session other = newCandidate();
        int otherApp = idOf(other.apply(PRIYAS_JOB, PDF, Map.of()).body());
        Path otherFile = UPLOADS.resolve(jdbc.queryForObject(
                "SELECT resume_file_path FROM applications WHERE id = ?", String.class, otherApp));

        // The password is asked again; a wrong one deletes nothing.
        HttpResponse<String> wrong = me.post("/api/auth/delete-account", "{\"password\":\"not-my-password\"}");
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(me.post("/api/auth/delete-account", "{}").statusCode()).isEqualTo(400);
        assertThat(countFor(myApp)).as("rows after refused attempts").isGreaterThan(0);

        // A recruiter cannot use it (they own jobs other people applied to).
        assertThat(priya.post("/api/auth/delete-account", "{\"password\":\"" + SEED_PASSWORD + "\"}").statusCode())
                .isEqualTo(403);

        HttpResponse<String> done = me.post("/api/auth/delete-account", "{\"password\":\"" + SEED_PASSWORD + "\"}");
        assertThat(done.statusCode()).isEqualTo(204);
        assertThat(done.headers().firstValue("Set-Cookie")).hasValueSatisfying(
                cookie -> assertThat(cookie).startsWith(AuthCookies.CANDIDATE + "=").contains("Max-Age=0"));

        // Nothing left: not the user, not the application, not one row made from it, not the file.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ? OR lower(email) = lower(?)",
                Integer.class, me.userId(), myEmail)).isZero();
        assertThat(countFor(myApp)).as("rows left in any table").isZero();
        assertThat(Files.exists(myFile)).as("resume file").isFalse();

        // The old login cookie is worthless now, and the account cannot log in.
        assertThat(send(get("/api/auth/me", me.cookie())).statusCode()).isEqualTo(401);
        assertThat(send(postJson("/api/auth/login", "{\"email\":\"" + myEmail + "\",\"password\":\""
                + SEED_PASSWORD + "\"}", null)).statusCode()).isEqualTo(401);

        // The other candidate is untouched, and the recruiter's job still works.
        assertThat(countFor(otherApp)).isEqualTo(1);
        assertThat(Files.exists(otherFile)).isTrue();
        assertThat(priya.get("/api/applications/job/" + PRIYAS_JOB).statusCode()).isEqualTo(200);
    }

    /** Rows for one application across every table that holds its data. */
    private int countFor(int applicationId) {
        int total = 0;
        for (String table : List.of("applications", "ai_analyses", "resume_chunks", "search_index_queue",
                "ai_suggestions", "outbox_events")) {
            String column = "applications".equals(table) ? "id" : "application_id";
            total += jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + " = ?",
                    Integer.class, applicationId);
        }
        return total;
    }

    // ---------------------------------------------------------- integrations: email, webhook, CSV

    @Test
    void stageChangesEmailTheCandidateAndSignAWebhookButARejectionEmailWaits() throws Exception {
        Session candidate = newCandidate();
        String address = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, candidate.userId());
        Session priya = login(PRIYA, SEED_PASSWORD);
        int appId = idOf(candidate.apply(PRIYAS_JOB, PDF, Map.of()).body());
        String stagePath = "/api/applications/" + appId + "/stage";
        assertThat(priya.patch(stagePath, "{\"stage\":\"SCREENING\"}").statusCode()).isEqualTo(200);
        assertThat(priya.patch(stagePath, "{\"stage\":\"INTERVIEW\"}").statusCode()).isEqualTo(200);

        // The interview email really arrives at the mail server; screening sends none.
        List<JsonNode> mails = waitFor(() -> mailsTo(address), found -> found.size() == 1);
        assertThat(mails.get(0).path("Subject").asString()).isEqualTo("Interview invitation: Backend Software Engineer");

        // The webhook got both changes, each signed: the receiver can recompute the signature.
        List<Map<String, String>> calls = waitFor(() -> webhookCallsFor(appId), found -> found.size() == 2);
        for (Map<String, String> call : calls) {
            assertThat(call.get("signature")).isEqualTo("sha256=" + WebhookSender.sign(
                    WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), call.get("timestamp") + "." + call.get("body")));
            assertThat(call.get("body")).doesNotContain(address); // ids and stages only
        }
        assertThat(calls).extracting(c -> json.readTree(c.get("body")).path("data").path("toStage").asString())
                .containsExactlyInAnyOrder("SCREENING", "INTERVIEW");

        // A rejection: the webhook is told at once, but the email waits for the 48-hour notice delay.
        assertThat(priya.patch(stagePath, "{\"stage\":\"REJECTED\"}").statusCode()).isEqualTo(200);
        waitFor(() -> webhookCallsFor(appId), found -> found.size() == 3);
        LocalDateTime sendAt = jdbc.queryForObject("SELECT deliver_after FROM outbox_events WHERE application_id = ?"
                + " AND channel = 'EMAIL' AND status = 'PENDING'", LocalDateTime.class, appId);
        assertThat(sendAt).isAfter(LocalDateTime.now().plusHours(47));
        assertThat(mailsTo(address)).hasSize(1); // the sender has run several times since: still nothing

        // Two days later (moved back in the database instead of waiting), it is sent.
        jdbc.update("UPDATE outbox_events SET deliver_after = ? WHERE application_id = ? AND status = 'PENDING'",
                LocalDateTime.now().minusMinutes(1), appId);
        mails = waitFor(() -> mailsTo(address), found -> found.size() == 2);
        assertThat(mails).extracting(m -> m.path("Subject").asString())
                .contains("Your application for Backend Software Engineer");
        // The sender marks the row SENT just after the mail server took the email: wait for that too.
        waitFor(() -> jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE application_id = ? AND status <> 'SENT'",
                Integer.class, appId), unsent -> unsent == 0);
    }

    @Test
    void onlyTheOwningRecruiterCanExportTheCandidatesAsCsvAndFormulasAreDefused() throws Exception {
        Session candidate = newCandidate();
        candidate.apply(PRIYAS_JOB, PDF, Map.of());
        jdbc.update("UPDATE users SET full_name = ? WHERE id = ?", "=HYPERLINK(\"http://evil\")", candidate.userId());
        String path = "/api/applications/job/" + PRIYAS_JOB + "/export";

        HttpResponse<String> csv = login(PRIYA, SEED_PASSWORD).get(path);
        assertThat(csv.statusCode()).isEqualTo(200);
        assertThat(csv.headers().firstValue("Content-Type").orElse("")).startsWith("text/csv");
        assertThat(csv.headers().firstValue("Content-Disposition").orElse(""))
                .contains("attachment").contains("job-1-candidates.csv");
        assertThat(csv.body()).startsWith("\uFEFFRank,Candidate,Email,Stage")
                .contains("\"'=HYPERLINK(\"\"http://evil\"\")\""); // shown as text, never run as a formula

        assertThat(newRecruiter().get(path).statusCode()).isEqualTo(404); // not their job
        assertThat(candidate.get(path).statusCode()).isEqualTo(403);    // candidates never see this list
    }

    @Test
    void theNightlyCleanupDeletesOnlyOldFinishedNotifications() throws Exception {
        int appId = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body());
        LocalDateTime old = LocalDateTime.now().minusDays(40);
        LocalDateTime recent = LocalDateTime.now().minusDays(2);
        String insert = "INSERT INTO outbox_events (channel, application_id, payload, deliver_after, status, created_at)"
                + " VALUES ('EMAIL', ?, CAST(? AS jsonb), ?, ?, ?)";
        jdbc.update(insert, appId, "{\"case\":\"old sent\"}", old, "SENT", old);
        jdbc.update(insert, appId, "{\"case\":\"old failed\"}", old, "FAILED", old);
        jdbc.update(insert, appId, "{\"case\":\"old but still waiting\"}", LocalDateTime.now().plusDays(1), "PENDING", old);
        jdbc.update(insert, appId, "{\"case\":\"recent sent\"}", recent, "SENT", recent);

        assertThat(outboxCleanup.deleteOldNotifications()).isGreaterThanOrEqualTo(2);

        assertThat(jdbc.queryForList("SELECT payload->>'case' FROM outbox_events WHERE application_id = ? ORDER BY id",
                String.class, appId)).containsExactly("old but still waiting", "recent sent");
    }

    /** Emails Mailpit received for one address. */
    private List<JsonNode> mailsTo(String address) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                + MAILPIT.getMappedPort(8025) + "/api/v1/messages?limit=500")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        List<JsonNode> found = new java.util.ArrayList<>();
        for (JsonNode message : json.readTree(res.body()).path("messages")) {
            for (JsonNode to : message.path("To")) {
                if (address.equalsIgnoreCase(to.path("Address").asString(""))) {
                    found.add(message);
                }
            }
        }
        return found;
    }

    private List<Map<String, String>> webhookCallsFor(int applicationId) {
        return WEBHOOK_CALLS.stream()
                .filter(call -> json.readTree(call.get("body")).path("data").path("applicationId").asInt()
                        == applicationId)
                .toList();
    }

    private interface Check<T> {
        T get() throws Exception;
    }

    /** The outbox delivers in the background: ask again for up to 15 s until the condition holds. */
    private static <T> T waitFor(Check<T> check, java.util.function.Predicate<T> done) throws Exception {
        T value = check.get();
        for (int i = 0; i < 75 && !done.test(value); i++) {
            Thread.sleep(200);
            value = check.get();
        }
        assertThat(done.test(value)).as("condition reached in time, last value: %s", value).isTrue();
        return value;
    }

    private static HttpServer startWebhookReceiver() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/hook", exchange -> {
                WEBHOOK_CALLS.add(Map.of(
                        "body", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                        "signature", String.valueOf(exchange.getRequestHeaders().getFirst(WebhookSender.SIGNATURE_HEADER)),
                        "timestamp", String.valueOf(exchange.getRequestHeaders().getFirst(WebhookSender.TIMESTAMP_HEADER))));
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------- health checks

    @Test
    void readinessChecksTheRealDatabaseAndQueue() throws Exception {
        HttpResponse<String> res = send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + managementPort + "/actuator/health/readiness")).build());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("\"status\":\"UP\"", "\"db\"", "\"rabbit\"")
                .doesNotContain("jdbc:", "localhost"); // components only, no connection details
    }

    // ------------------------------------------------------------ request IDs

    @Test
    void everyResponseCarriesARequestIdEvenWhenRefused() throws Exception {
        HttpResponse<String> refused = send(get("/api/applications/mine", null));
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.headers().firstValue("X-Request-ID")).hasValueSatisfying(
                id -> assertThat(id).matches("[0-9a-f-]{36}"));
    }

    @Test
    void aSafeIncomingRequestIdIsKeptAnUnsafeOneIsReplaced() throws Exception {
        String safe = "trace-1234abcd";
        assertThat(send(request("/api/jobs", null).header("X-Request-ID", safe).GET().build())
                .headers().firstValue("X-Request-ID")).contains(safe);

        // Quotes and braces could forge fields in JSON logs ("log injection"), so it is not trusted.
        String unsafe = "abc\"},\"level\":\"ERROR";
        assertThat(send(request("/api/jobs", null).header("X-Request-ID", unsafe).GET().build())
                .headers().firstValue("X-Request-ID")).hasValueSatisfying(
                        id -> assertThat(id).isNotEqualTo(unsafe).matches("[0-9a-f-]{36}"));
    }

    @Test
    void healthIsNotOnThePublicApiPort() throws Exception {
        // The management port is internal; the public port must not serve it.
        assertThat(send(get("/actuator/health", null)).statusCode()).isNotEqualTo(200);
        assertThat(send(get("/actuator/prometheus", null)).statusCode()).isNotEqualTo(200);
    }

    @Test
    void metricsCountRealLoginsAndAreOnlyOnTheInternalPort() throws Exception {
        login(PRIYA, SEED_PASSWORD);
        send(postJson("/api/auth/login", "{\"email\":\"" + PRIYA + "\",\"password\":\"WrongPassword1\"}", null));

        HttpResponse<String> metrics = send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + managementPort + "/actuator/prometheus")).build());
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body())
                .containsPattern("ats_logins_total\\{application=\"core-service\",outcome=\"success\"} [1-9]")
                .containsPattern("ats_logins_total\\{application=\"core-service\",outcome=\"failure\"} [1-9]")
                .contains("http_server_requests_seconds_bucket"); // response-time buckets per endpoint
    }

    // --------------------------------------------------------- database rules

    @Test
    void emailIsUniqueIgnoringCaseInTheApiAndInTheDatabaseItself() throws Exception {
        String email = unique("Case") + "@Example.com";
        assertThat(register("Case One", email).statusCode()).isEqualTo(201);
        assertThat(register("Case Two", email.toUpperCase()).statusCode()).isEqualTo(409);

        // Even code that skips the Java check cannot insert it. Java stores emails lowercased, so the
        // UPPERCASE form passes the plain UNIQUE rule: only the lower(email) index can refuse it.
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (full_name, email, password_hash, role) VALUES (?, ?, ?, ?)",
                "Sneaky", email.toUpperCase(), "x", "CANDIDATE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void changesWithoutTheCsrfHeaderAreRefused() throws Exception {
        Session candidate = newCandidate();
        HttpRequest noHeader = HttpRequest.newBuilder(url("/api/auth/logout"))
                .header("Cookie", candidate.cookie())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        assertThat(send(noHeader).statusCode()).isEqualTo(403);
    }

    // ------------------------------------------------------ the main journey

    @Test
    void candidateAppliesAndOnlyTheOwningRecruiterCanSeeAndMoveIt() throws Exception {
        Session candidate = newCandidate();
        Session priya = login(PRIYA, SEED_PASSWORD);
        Session otherRecruiter = newRecruiter();

        // 1. Apply. A forged candidateId in the form is ignored: the login decides who applies.
        HttpResponse<String> applied = candidate.apply(PRIYAS_JOB, PDF, Map.of("candidateId", "1"));
        assertThat(applied.statusCode()).isEqualTo(201);
        int appId = idOf(applied.body());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT candidate_id, stage, parse_status, resume_file_path FROM applications WHERE id = ?", appId);
        assertThat(row.get("candidate_id")).isEqualTo(candidate.userId());
        assertThat(row.get("stage")).isEqualTo("APPLIED");
        assertThat(row.get("parse_status")).isEqualTo("PENDING");
        assertThat(UPLOADS.resolve((String) row.get("resume_file_path"))).exists().hasBinaryContent(PDF);

        // 2. A scoring job for Python is waiting on the real queue.
        //    It carries the same request ID as the upload, so Python's logs can be matched to Java's.
        String uploadRequestId = applied.headers().firstValue("X-Request-ID").orElseThrow();
        assertThat(queuedRequestIdsByApplication()).containsEntry(appId, uploadRequestId);

        // 3. Applying twice to the same job is refused.
        assertThat(candidate.apply(PRIYAS_JOB, PDF, Map.of()).statusCode()).isEqualTo(409);

        // 4. Priya (owns the job) sees the candidate and can open the resume.
        HttpResponse<String> list = priya.get("/api/applications/job/" + PRIYAS_JOB);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains("\"id\":" + appId);
        assertThat(priya.get("/api/applications/" + appId + "/resume").statusCode()).isEqualTo(200);

        // 4b. What the Python scorer writes (decision + JSONB reasons) reaches Priya through the API.
        jdbc.update("UPDATE applications SET ats_decision = 'NEEDS_REVIEW', score_breakdown = CAST(? AS jsonb) WHERE id = ?",
                "{\"weights\": {\"required\": 0.7}, \"required\": {\"matched\": [\"Java\"], \"missing\": [\"AWS\"]}}",
                appId);
        String withReasons = priya.get("/api/applications/job/" + PRIYAS_JOB).body();
        assertThat(withReasons).contains("\"atsDecision\":\"NEEDS_REVIEW\"");
        assertThat(withReasons).contains("\"required\":{\"matched\":[\"Java\"],\"missing\":[\"AWS\"]");

        // 5. Another recruiter: everything about this job looks like it does not exist.
        assertThat(otherRecruiter.get("/api/applications/job/" + PRIYAS_JOB).statusCode()).isEqualTo(404);
        assertThat(otherRecruiter.get("/api/applications/" + appId + "/resume").statusCode()).isEqualTo(404);
        assertThat(otherRecruiter.patch("/api/applications/" + appId + "/stage", "{\"stage\":\"REJECTED\"}")
                .statusCode()).isEqualTo(404);
        assertThat(stageOf(appId)).isEqualTo("APPLIED");

        // 6. Candidates cannot use recruiter endpoints.
        assertThat(candidate.get("/api/applications/job/" + PRIYAS_JOB).statusCode()).isEqualTo(403);

        // 7. Priya moves the candidate. Skipping stages is refused; the next stage works.
        assertThat(priya.patch("/api/applications/" + appId + "/stage", "{\"stage\":\"OFFER\"}")
                .statusCode()).isEqualTo(400);
        assertThat(priya.patch("/api/applications/" + appId + "/stage", "{\"stage\":\"SCREENING\"}")
                .statusCode()).isEqualTo(200);
        // Java's save never touches the scorer's reasons (read-only column).
        assertThat(jdbc.queryForObject("SELECT score_breakdown->'required'->>'missing' FROM applications WHERE id = ?",
                String.class, appId)).isEqualTo("[\"AWS\"]");
        assertThat(stageOf(appId)).isEqualTo("SCREENING");

        // 8. The candidate sees the new stage, and no score (that stays with the recruiter).
        HttpResponse<String> mine = candidate.get("/api/applications/mine");
        assertThat(mine.statusCode()).isEqualTo(200);
        assertThat(mine.body()).contains("\"id\":" + appId, "\"stage\":\"SCREENING\"",
                "\"jobTitle\":\"Backend Software Engineer\"").doesNotContain("matchScore");
    }

    @Test
    void aRejectionReachesTheCandidateOnlyAfterTheNoticeDelay() throws Exception {
        Session candidate = newCandidate();
        Session priya = login(PRIYA, SEED_PASSWORD);
        int appId = idOf(candidate.apply(PRIYAS_JOB, PDF, Map.of()).body());

        HttpResponse<String> rejected = priya.patch("/api/applications/" + appId + "/stage", "{\"stage\":\"REJECTED\"}");
        assertThat(rejected.statusCode()).isEqualTo(200);
        assertThat(rejected.body()).contains("\"stage\":\"REJECTED\"")
                .containsPattern("\"rejectionShownToCandidateAt\":\"[0-9T:.-]+Z\""); // an exact moment, in UTC

        // The default delay is 48 hours: the candidate still sees where they were before.
        HttpResponse<String> mine = candidate.get("/api/applications/mine");
        assertThat(mine.body()).contains("\"id\":" + appId, "\"stage\":\"APPLIED\"").doesNotContain("REJECTED");
        assertThat(jdbc.queryForObject("SELECT previous_stage FROM applications WHERE id = ?", String.class, appId))
                .isEqualTo("APPLIED");

        // Two days later (moved back in the database, instead of waiting), it is shown.
        jdbc.update("UPDATE applications SET stage_changed_at = stage_changed_at - INTERVAL '49 hours' WHERE id = ?", appId);
        assertThat(candidate.get("/api/applications/mine").body()).contains("\"stage\":\"REJECTED\"");
    }

    @Test
    void onlyTheOwningRecruiterSeesTheAiAnalysisAndItIsReadFromTheRealTable() throws Exception {
        Session candidate = newCandidate();
        Session priya = login(PRIYA, SEED_PASSWORD);
        int appId = idOf(candidate.apply(PRIYAS_JOB, PDF, Map.of()).body());

        // Before the AI worker has a row: nothing to show yet.
        assertThat(priya.get("/api/applications/" + appId + "/ai-analysis").body())
                .contains("\"status\":\"NOT_AVAILABLE\"");

        // What the Python AI worker writes (it does not run in this test), straight into the table.
        jdbc.update("""
                INSERT INTO ai_analyses (application_id, status, model, prompt_version, summary, skills, unverified_count)
                VALUES (?, 'DONE', 'test-model', 'v1', 'Java backend developer.', ?::jsonb, 1)
                """, appId, """
                [{"skill":"Java","verdict":"FOUND","evidence":"Built APIs in Java 21."},
                 {"skill":"Docker","verdict":"UNVERIFIED","evidence":"should never be shown"},
                 {"skill":"Kafka","verdict":"MADE_UP","evidence":"x"}]""");

        HttpResponse<String> analysis = priya.get("/api/applications/" + appId + "/ai-analysis");
        assertThat(analysis.statusCode()).isEqualTo(200);
        assertThat(analysis.body()).contains("\"status\":\"DONE\"", "\"model\":\"test-model\"",
                "\"summary\":\"Java backend developer.\"",
                "{\"skill\":\"Java\",\"verdict\":\"FOUND\",\"evidence\":\"Built APIs in Java 21.\"}",
                "{\"skill\":\"Docker\",\"verdict\":\"UNVERIFIED\",\"evidence\":null}",
                "{\"skill\":\"Kafka\",\"verdict\":\"UNVERIFIED\",\"evidence\":null}")
                .doesNotContain("should never be shown");

        // Another recruiter: same 404 as for an application that does not exist. A candidate: 403.
        assertThat(newRecruiter().get("/api/applications/" + appId + "/ai-analysis").statusCode()).isEqualTo(404);
        assertThat(priya.get("/api/applications/999999/ai-analysis").statusCode()).isEqualTo(404);
        assertThat(candidate.get("/api/applications/" + appId + "/ai-analysis").statusCode()).isEqualTo(403);
    }

    @Test
    void resumeSearchFindsByMeaningAndByWordsButOnlyInMyOwnJobs() throws Exception {
        Session priya = login(PRIYA, SEED_PASSWORD);
        Session other = newRecruiter();
        int otherJob = idOf(other.post("/api/jobs",
                "{\"title\":\"Other team\",\"description\":\"d\",\"requiredSkills\":[\"Kubernetes\"]}").body());
        int byMeaning = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body());
        int byWords = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body());
        int othersCandidate = idOf(newCandidate().apply(otherJob, PDF, Map.of()).body());

        // What the Python indexer writes: passages with embeddings. [1,0,...] = the same meaning as
        // every question from the fake service; [0,1,0,...] = unrelated (cosine distance 1).
        addPassage(byMeaning, "Ran containerised services in production for three years.", 0);
        addPassage(byWords, "Certified Kubernetes administrator.", 1);
        addPassage(othersCandidate, "Kubernetes and containers every day.", 0); // another recruiter's job

        String both = priya.get("/api/search/resumes?q=Kubernetes").body();
        assertThat(both).contains("\"byMeaning\":true",
                        "\"applicationId\":" + byMeaning, "\"matchedBy\":\"MEANING\"",
                        "\"applicationId\":" + byWords, "\"matchedBy\":\"WORDS\"",
                        "\"passage\":\"Certified Kubernetes administrator.\"")
                .doesNotContain("\"applicationId\":" + othersCandidate + ",");

        // The resume engine is down: search still works, by words only, and says so.
        embeddingUp = false;
        try {
            String wordsOnly = priya.get("/api/search/resumes?q=Kubernetes").body();
            assertThat(wordsOnly).contains("\"byMeaning\":false", "\"applicationId\":" + byWords)
                    .doesNotContain("\"applicationId\":" + byMeaning + ",");
            // Any important word is enough: the passage has "Kubernetes" but not "payments".
            assertThat(priya.get("/api/search/resumes?q=Kubernetes%20payments").body())
                    .contains("\"applicationId\":" + byWords);
            // Only stop words (and query syntax): nothing to match, and no error.
            HttpResponse<String> stopWords = priya.get("/api/search/resumes?q=the%20and%20%22%20%7C%20or");
            assertThat(stopWords.statusCode()).isEqualTo(200);
            assertThat(stopWords.body()).contains("\"results\":[]");
        } finally {
            embeddingUp = true;
        }

        // Filtering by someone else's job finds nothing; their recruiter finds only their own.
        assertThat(priya.get("/api/search/resumes?q=Kubernetes&jobId=" + otherJob).body())
                .contains("\"results\":[]");
        assertThat(other.get("/api/search/resumes?q=Kubernetes").body())
                .contains("\"applicationId\":" + othersCandidate)
                .doesNotContain("\"applicationId\":" + byWords + ",");

        assertThat(priya.get("/api/search/resumes?q=x").statusCode()).isEqualTo(400);
        assertThat(newCandidate().get("/api/search/resumes?q=Kubernetes").statusCode()).isEqualTo(403);
    }

    @Test
    void theAssistantReadsOnlyMyDataAndNeverSendsEmailAddressesToTheModel() throws Exception {
        Session priya = login(PRIYA, SEED_PASSWORD);
        int applicant = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body());
        // Other tests add applicants to the same job, and the tool returns the top 5 only. Unscored
        // applicants tie and the oldest ranks first, so make this one the oldest: it is always on the list.
        jdbc.update("UPDATE applications SET applied_at = TIMESTAMP '2000-01-01 00:00' WHERE id = ?", applicant);
        LLM_REQUESTS.clear();

        // The model asks for Priya's ranked candidates, then answers.
        LLM_REPLIES.add(toolCall("call_1", "get_ranked_candidates", "{\\\"job_id\\\":" + PRIYAS_JOB + "}"));
        LLM_REPLIES.add(finalAnswer("The newest applicant is #" + applicant + "."));
        HttpResponse<String> res = priya.post("/api/assistant/ask", "{\"question\":\"Who applied to my job?\"}");

        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("The newest applicant is #" + applicant,
                "\"tool\":\"get_ranked_candidates\"", "\"ok\":true", "\"model\":\"openai/gpt-oss-20b\"");
        assertThat(LLM_REQUESTS).hasSize(2);
        assertThat(LLM_REQUESTS.get(1)).contains("\"role\":\"tool\"", "\"tool_call_id\":\"call_1\"",
                "\\\"application_id\\\":" + applicant); // escaped: the tool result is a JSON string inside JSON
        // Names and scores go to the model; email addresses never do (not Priya's, not the candidates').
        assertThat(String.join("\n", LLM_REQUESTS)).doesNotContain("@example.com", "@smartats.com");
        assertThat(LLM_AUTH_HEADERS).allMatch("Bearer test-key"::equals);
        assertThat(LLM_REQUESTS.get(0)).contains("\"reasoning_effort\":\"low\"", "\"temperature\":0.0");

        // Another recruiter's assistant cannot read Priya's job: the tool reports "not found".
        Session other = newRecruiter();
        LLM_REPLIES.add(toolCall("call_2", "get_ranked_candidates", "{\\\"job_id\\\":" + PRIYAS_JOB + "}"));
        LLM_REPLIES.add(finalAnswer("I could not find that job."));
        assertThat(other.post("/api/assistant/ask", "{\"question\":\"Show job candidates\"}").body())
                .contains("\"ok\":false", "\"note\":\"not found\"")
                .doesNotContain("\"application_id\":" + applicant);
        assertThat(LLM_REQUESTS.get(LLM_REQUESTS.size() - 1)).contains("not found")
                .doesNotContain("\\\"application_id\\\":" + applicant);

        // A malformed tool call from the model (provider says tool_use_failed) is retried once, warmer.
        int before = LLM_REQUESTS.size();
        LLM_REPLIES.add(new String[] {"400", "{\"error\":{\"code\":\"tool_use_failed\",\"message\":\"x\"}}"});
        LLM_REPLIES.add(finalAnswer("Second try worked."));
        assertThat(priya.post("/api/assistant/ask", "{\"question\":\"Anything new?\"}").body())
                .contains("Second try worked.");
        assertThat(LLM_REQUESTS.subList(before, LLM_REQUESTS.size())).hasSize(2);
        assertThat(LLM_REQUESTS.get(before + 1)).contains("\"temperature\":0.4");

        // The provider's rate limit becomes "busy, try again" with its Retry-After, not an error page.
        LLM_REPLIES.add(new String[] {"429", "{\"error\":{\"message\":\"rate limited\"}}"});
        HttpResponse<String> busy = priya.post("/api/assistant/ask", "{\"question\":\"Who applied?\"}");
        assertThat(busy.statusCode()).isEqualTo(503);
        assertThat(busy.headers().firstValue("Retry-After")).contains("7");

        // Candidates and anonymous visitors cannot use it.
        assertThat(newCandidate().post("/api/assistant/ask", "{\"question\":\"Who else applied?\"}")
                .statusCode()).isEqualTo(403);
        assertThat(send(postJson("/api/assistant/ask", "{\"question\":\"hello there\"}", null)).statusCode())
                .isEqualTo(401);
    }

    @Test
    void aiSuggestionsChangeNothingUntilTheRecruiterApproves() throws Exception {
        Session priya = login(PRIYA, SEED_PASSWORD);
        int app = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body()); // stays APPLIED (no scorer here)

        // The model proposes a move. The candidate does NOT move.
        LLM_REPLIES.add(toolCall("s1", "suggest_stage_change", "{\\\"application_id\\\":" + app
                + ",\\\"to_stage\\\":\\\"SCREENING\\\",\\\"reason\\\":\\\"Resume lists every required skill.\\\"}"));
        LLM_REPLIES.add(finalAnswer("I suggested moving them to screening; it awaits your approval."));
        assertThat(priya.post("/api/assistant/ask", "{\"question\":\"Move the new applicant forward\"}").body())
                .contains("\"tool\":\"suggest_stage_change\"", "\"ok\":true", "awaiting approval");
        assertThat(stageOf(app)).isEqualTo("APPLIED");

        String pending = priya.get("/api/suggestions").body();
        assertThat(pending).contains("\"applicationId\":" + app, "\"status\":\"PENDING\"", "\"toStage\":\"SCREENING\"",
                "\"reason\":\"Resume lists every required skill.\"", "\"model\":\"openai/gpt-oss-20b\"");
        int suggestion = Integer.parseInt(find(pending, "\"id\":(\\d+),\"applicationId\":" + app));

        // The AI may not propose a rejection, and a second open suggestion is refused.
        LLM_REPLIES.add(toolCall("s2", "suggest_stage_change", "{\\\"application_id\\\":" + app
                + ",\\\"to_stage\\\":\\\"REJECTED\\\",\\\"reason\\\":\\\"Missing too many skills.\\\"}"));
        LLM_REPLIES.add(finalAnswer("I cannot suggest rejections."));
        assertThat(priya.post("/api/assistant/ask", "{\"question\":\"Reject them\"}").body()).contains("\"ok\":false");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO ai_suggestions (application_id, from_stage, to_stage, "
                + "reason, model, requested_by, created_at) VALUES (?, 'INTERVIEW', 'OFFER', 'x', 'm', ?, now())",
                app, priya.userId())).isInstanceOf(DataIntegrityViolationException.class); // the database refuses too

        // Nobody else can see or decide it.
        Session other = newRecruiter();
        assertThat(other.get("/api/suggestions").body()).doesNotContain("\"applicationId\":" + app + ",");
        assertThat(other.post("/api/suggestions/" + suggestion + "/approve", "{}").statusCode()).isEqualTo(404);
        assertThat(newCandidate().get("/api/suggestions").statusCode()).isEqualTo(403);
        assertThat(stageOf(app)).isEqualTo("APPLIED");

        // Priya approves: now the candidate moves, and the decision is on record.
        HttpResponse<String> approved = priya.post("/api/suggestions/" + suggestion + "/approve", "{}");
        assertThat(approved.statusCode()).isEqualTo(200);
        assertThat(approved.body()).contains("\"status\":\"APPROVED\"");
        assertThat(stageOf(app)).isEqualTo("SCREENING");
        assertThat(jdbc.queryForObject("SELECT decided_by FROM ai_suggestions WHERE id = ?", Integer.class, suggestion))
                .isEqualTo(priya.userId());
        assertThat(priya.post("/api/suggestions/" + suggestion + "/approve", "{}").statusCode()).isEqualTo(409);

        // A suggestion that no longer fits (she rejected the candidate by hand meanwhile) moves nobody.
        int next = jdbc.queryForObject("INSERT INTO ai_suggestions (application_id, from_stage, to_stage, reason, "
                + "model, requested_by, created_at) VALUES (?, 'SCREENING', 'INTERVIEW', 'Strong backend resume.', 'm', ?, "
                + "now()) RETURNING id", Integer.class, app, priya.userId());
        assertThat(priya.patch("/api/applications/" + app + "/stage", "{\"stage\":\"REJECTED\"}").statusCode()).isEqualTo(200);
        assertThat(priya.post("/api/suggestions/" + next + "/approve", "{}").body()).contains("\"status\":\"OUTDATED\"");
        assertThat(stageOf(app)).isEqualTo("REJECTED");

        // Declining is recorded and moves nobody.
        int third = idOf(newCandidate().apply(PRIYAS_JOB, PDF, Map.of()).body());
        int declined = jdbc.queryForObject("INSERT INTO ai_suggestions (application_id, from_stage, to_stage, reason, "
                + "model, requested_by, created_at) VALUES (?, 'APPLIED', 'SCREENING', 'Looks promising.', 'm', ?, now()) "
                + "RETURNING id", Integer.class, third, priya.userId());
        assertThat(priya.post("/api/suggestions/" + declined + "/decline", "{}").body()).contains("\"status\":\"DECLINED\"");
        assertThat(stageOf(third)).isEqualTo("APPLIED");
    }

    private static String find(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as("%s in %s", regex, text).isTrue();
        return m.group(1);
    }

    private static String[] toolCall(String id, String tool, String argumentsJson) {
        return new String[] {"200", "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{\"role\":\"assistant\","
                + "\"content\":null,\"tool_calls\":[{\"id\":\"" + id + "\",\"type\":\"function\",\"function\":"
                + "{\"name\":\"" + tool + "\",\"arguments\":\"" + argumentsJson + "\"}}]}}],"
                + "\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":5}}"};
    }

    private static String[] finalAnswer(String text) {
        return new String[] {"200", "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\","
                + "\"content\":\"" + text + "\"}}],\"usage\":{\"prompt_tokens\":80,\"completion_tokens\":10}}"};
    }

    private static HttpServer startFakeLlm() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                LLM_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                LLM_AUTH_HEADERS.add(exchange.getRequestHeaders().getFirst("Authorization"));
                String[] reply = LLM_REPLIES.pollFirst();
                if (reply == null) {
                    reply = finalAnswer("No scripted reply.");
                }
                byte[] body = reply[1].getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                if ("429".equals(reply[0])) {
                    exchange.getResponseHeaders().add("Retry-After", "7");
                }
                exchange.sendResponseHeaders(Integer.parseInt(reply[0]), body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void addPassage(int applicationId, String text, int hotDimension) {
        StringBuilder vector = new StringBuilder("[");
        for (int i = 0; i < 384; i++) {
            vector.append(i == 0 ? "" : ",").append(i == hotDimension ? "1" : "0");
        }
        jdbc.update("INSERT INTO resume_chunks (application_id, chunk_no, content, embedding) VALUES (?, 0, ?, ?::vector)",
                applicationId, text, vector.append(']').toString());
    }

    private static HttpServer startFakeEmbeddingService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/embed", exchange -> {
                exchange.getRequestBody().readAllBytes();
                StringBuilder vector = new StringBuilder("[1");
                for (int i = 1; i < 384; i++) {
                    vector.append(",0");
                }
                byte[] body = ("{\"model\":\"fake\",\"embedding\":" + vector + "]}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(embeddingUp ? 200 : 503, embeddingUp ? body.length : -1);
                if (embeddingUp) {
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void listsComeBackOnePageAtATimeNewestFirst() throws Exception {
        Session recruiter = newRecruiter(); // a fresh recruiter, so the totals are exactly ours
        int[] ids = new int[3];
        for (int i = 0; i < 3; i++) {
            HttpResponse<String> created = recruiter.post("/api/jobs",
                    "{\"title\":\"Paging job " + i + "\",\"description\":\"x\",\"requiredSkills\":[\"Java\"]}");
            assertThat(created.statusCode()).isEqualTo(201);
            ids[i] = idOf(created.body());
        }

        HttpResponse<String> first = recruiter.get("/api/jobs/mine?page=0&size=2");
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.body()).contains("\"page\":0", "\"size\":2", "\"totalItems\":3", "\"totalPages\":2");
        // Newest first: the last job created leads page 0, the first one created is alone on page 1.
        assertThat(first.body().indexOf("\"id\":" + ids[2])).isGreaterThan(-1)
                .isLessThan(first.body().indexOf("\"id\":" + ids[1]));
        assertThat(first.body()).doesNotContain("\"id\":" + ids[0] + ",");

        HttpResponse<String> second = recruiter.get("/api/jobs/mine?page=1&size=2");
        assertThat(second.body()).contains("\"id\":" + ids[0] + ",", "\"page\":1")
                .doesNotContain("\"id\":" + ids[1] + ",");

        // Past the end: an empty page, not an error.
        assertThat(recruiter.get("/api/jobs/mine?page=5&size=2").body()).contains("\"items\":[]");
    }

    @Test
    void badPageParametersAre400WithAClearMessage() throws Exception {
        HttpResponse<String> tooBig = send(get("/api/jobs?size=101", null));
        assertThat(tooBig.statusCode()).isEqualTo(400);
        assertThat(tooBig.body()).contains("size must be between 1 and 100");

        assertThat(send(get("/api/jobs?page=-1", null)).statusCode()).isEqualTo(400);

        HttpResponse<String> notANumber = send(get("/api/jobs?page=abc", null));
        assertThat(notANumber.statusCode()).isEqualTo(400);
        assertThat(notANumber.body()).isEqualTo("{\"error\":\"Invalid value for page.\"}");
    }

    @Test
    void theScoringQueueHasExactlyTheSettingsThePythonWorkerDeclares() {
        // The same arguments as QUEUE_ARGUMENTS in resume-engine-python/main.py. Declaring an existing
        // queue with different settings is refused by RabbitMQ (PRECONDITION_FAILED), and then the
        // worker could never connect. Re-declaring with equal settings is a harmless no-op.
        Map<String, Object> pythonArguments = Map.of(
                "x-queue-type", "quorum",
                "x-delivery-limit", RabbitMQConfig.DELIVERY_LIMIT,
                "x-dead-letter-exchange", "",
                "x-dead-letter-routing-key", RabbitMQConfig.FAILED_QUEUE);
        rabbit.execute(channel -> {
            channel.queueDeclare(RabbitMQConfig.FAILED_QUEUE, true, false, false, null);
            return channel.queueDeclare(RabbitMQConfig.RESUME_QUEUE, true, false, false, pythonArguments);
        });
    }

    @Test
    void aFileThatIsNotAPdfIsRefusedAndNothingIsStored() throws Exception {
        Session candidate = newCandidate();
        long filesBefore = countUploads();

        HttpResponse<String> res = candidate.apply(PRIYAS_JOB,
                "hello, I am not a PDF".getBytes(StandardCharsets.UTF_8), Map.of());

        assertThat(res.statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE candidate_id = ?",
                Integer.class, candidate.userId())).isZero();
        assertThat(countUploads()).isEqualTo(filesBefore);
    }

    // =============================================================== helpers

    /** One logged-in user: holds their login cookie, like a browser would. */
    private record Session(String cookie, int userId, ApplicationFlowIT it) {

        HttpResponse<String> get(String path) throws Exception {
            return it.send(it.get(path, cookie));
        }

        HttpResponse<String> post(String path, String json) throws Exception {
            return it.send(it.postJson(path, json, cookie));
        }

        HttpResponse<String> patch(String path, String json) throws Exception {
            return it.send(it.request(path, cookie)
                    .header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json))
                    .build());
        }

        /** Multipart form upload, the same request the React portal sends. */
        HttpResponse<String> apply(int jobId, byte[] file, Map<String, String> extraFields) throws Exception {
            String boundary = "----ats" + UUID.randomUUID();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            Map<String, String> fields = new java.util.LinkedHashMap<>(extraFields);
            fields.put("jobId", String.valueOf(jobId));
            for (Map.Entry<String, String> field : fields.entrySet()) {
                body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                        + field.getKey() + "\"\r\n\r\n" + field.getValue() + "\r\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"resume\"; "
                    + "filename=\"resume.pdf\"\r\nContent-Type: application/pdf\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            body.writeBytes(file);
            body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

            return it.send(it.request("/api/applications", cookie)
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                    .build());
        }
    }

    private Session newCandidate() throws Exception {
        HttpResponse<String> res = register("Test Candidate", unique("cand") + "@example.com");
        assertThat(res.statusCode()).isEqualTo(201);
        return new Session(cookieFrom(res), idOf(res.body()), this);
    }

    private Session newRecruiter() throws Exception {
        String email = unique("rec") + "@smartats.com";
        authService.createRecruiter("Other Recruiter", email, SEED_PASSWORD);
        return login(email, SEED_PASSWORD);
    }

    private Session login(String email, String password) throws Exception {
        HttpResponse<String> res = send(postJson("/api/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null));
        assertThat(res.statusCode()).as("login as %s", email).isEqualTo(200);
        return new Session(cookieFrom(res), idOf(res.body()), this);
    }

    private HttpResponse<String> register(String name, String email) throws Exception {
        return send(postJson("/api/auth/register", "{\"fullName\":\"" + name + "\",\"email\":\"" + email
                + "\",\"password\":\"" + SEED_PASSWORD + "\"}", null));
    }

    private HttpRequest.Builder request(String path, String cookie) {
        HttpRequest.Builder b = HttpRequest.newBuilder(url(path)).header("X-Requested-With", "XMLHttpRequest");
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        return b;
    }

    private HttpRequest get(String path, String cookie) {
        return request(path, cookie).GET().build();
    }

    private HttpRequest postJson(String path, String json, String cookie) {
        return request(path, cookie)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI url(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** Application id -> request ID header, for every message waiting on the scoring queue (takes them off). */
    private Map<Integer, String> queuedRequestIdsByApplication() {
        Map<Integer, String> found = new java.util.HashMap<>();
        Message message;
        while ((message = rabbit.receive(RabbitMQConfig.RESUME_QUEUE, 2000)) != null) {
            Map<?, ?> body = (Map<?, ?>) rabbit.getMessageConverter().fromMessage(message);
            found.put(((Number) body.get("applicationId")).intValue(),
                    message.getMessageProperties().getHeader(RabbitMQConfig.REQUEST_ID_HEADER));
        }
        return found;
    }

    private String stageOf(int applicationId) {
        return jdbc.queryForObject("SELECT stage FROM applications WHERE id = ?", String.class, applicationId);
    }

    private long countUploads() throws Exception {
        try (var files = Files.list(UPLOADS)) {
            return files.count();
        }
    }

    private static String cookieFrom(HttpResponse<String> res) {
        String header = res.headers().firstValue("Set-Cookie").orElseThrow();
        return header.substring(0, header.indexOf(';')); // "ats_candidate=..." or "ats_recruiter=..."
    }

    /** A request as one of the two websites sends it: naming itself in X-ATS-App. */
    private HttpRequest fromSite(String path, String cookie, String app) {
        return request(path, cookie).header(AuthCookies.APP_HEADER, app).GET().build();
    }

    private HttpRequest fromSitePost(String path, String cookie, String app) {
        return request(path, cookie).header(AuthCookies.APP_HEADER, app)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest fromSiteLogin(String email, String app) {
        return request("/api/auth/login", null).header(AuthCookies.APP_HEADER, app)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"email\":\"" + email + "\",\"password\":\"" + SEED_PASSWORD + "\"}"))
                .build();
    }

    private static int idOf(String json) {
        Matcher m = Pattern.compile("\"id\":(\\d+)").matcher(json);
        assertThat(m.find()).as("id in %s", json).isTrue();
        return Integer.parseInt(m.group(1));
    }

    private HttpResponse<String> askForReset(String email) throws Exception {
        return send(postJson("/api/auth/forgot-password", "{\"email\":\"" + email + "\"}", null));
    }

    private HttpResponse<String> resetPassword(String token, String password) throws Exception {
        return send(postJson("/api/auth/reset-password",
                "{\"token\":\"" + token + "\",\"password\":\"" + password + "\"}", null));
    }

    /** The reset links emailed to this address, newest first; waits (emails go out in the background). */
    private List<String> resetLinks(String address, int atLeast) throws Exception {
        List<JsonNode> mails = List.of();
        for (int i = 0; i < 50; i++) {
            mails = mailsTo(address).stream()
                    .filter(m -> m.path("Subject").asString("").equals("Reset your Smart ATS password")).toList();
            if (mails.size() >= atLeast) {
                break;
            }
            Thread.sleep(200);
        }
        List<String> links = new java.util.ArrayList<>();
        for (JsonNode mail : mails) {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                    + MAILPIT.getMappedPort(8025) + "/api/v1/message/" + mail.path("ID").asString(""))).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Matcher m = Pattern.compile("(http\\S+#reset=[A-Za-z0-9_-]+)").matcher(json.readTree(res.body()).path("Text").asString(""));
            assertThat(m.find()).as("link in the reset email").isTrue();
            links.add(m.group(1));
        }
        assertThat(links).as("reset emails to %s", address).hasSizeGreaterThanOrEqualTo(atLeast);
        return links;
    }

    /** A new password made up at run time, so no password is written in the code. */
    private static String randomPassword() {
        return "Pw-" + UUID.randomUUID();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Path createUploadDir() {
        try {
            return Files.createTempDirectory("ats-it-uploads");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
