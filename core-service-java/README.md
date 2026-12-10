# Core service (Java, Spring Boot)

The API behind both websites: login and roles, jobs, applications and the hiring pipeline,
resume search, the AI assistant and the approval of its suggestions. It publishes each new
resume to RabbitMQ for the resume engine to score.

## Run it on its own (for development)

Usually it runs in Docker with everything else (see the [main README](../README.md)). To run it
from your editor instead, start only Postgres and RabbitMQ, stop the container version, and pass
the passwords from `.env`:

```sh
docker compose up -d postgres rabbitmq
docker compose stop core-service
DB_PASSWORD=... MQ_PASSWORD=... ./mvnw spring-boot:run      # http://localhost:8080/api
```

All settings are environment variables with defaults, listed in
[application.properties](src/main/resources/application.properties).

## API documentation

With the service running, open **http://localhost:8080/api/docs** (Swagger UI). The raw OpenAPI 3.1
description is at `/api/openapi`. Both are generated from the controllers on every start, so they
cannot drift from the code, and an integration test fails if an endpoint has no summary.

To try calls from the page, run `POST /api/auth/login` first: the login cookie it sets is sent with
every later request. Set `API_DOCS_ENABLED=false` to switch the docs off.

## Test

```sh
./mvnw test      # Checkstyle + unit tests (fast, no Docker)
./mvnw verify    # + integration tests against real Postgres and RabbitMQ (Testcontainers, needs Docker)
```

## Where things are

| Package | What |
|---|---|
| `controller/` | REST endpoints (`/api/auth`, `/api/jobs`, `/api/applications`, `/api/search`, `/api/assistant`, `/api/suggestions`) |
| `service/` | Business rules: ownership checks, `StageRules` (the pipeline), suggestions, search |
| `security/` | JWT cookie filter, login rate limiter, the password-hashing bulkhead |
| `assistant/` | The agent loop, its tools, and the OpenAI-compatible model client |
| `notification/` | The outbox: queues emails and webhooks with each stage change, delivers and retries them ([docs](../docs/integrations.md)) |
| `observability/` | Business metrics and the request-id filter |
| `admin/` | `java -jar app.jar create-recruiter "Name" email`: the only way to make a recruiter account |
