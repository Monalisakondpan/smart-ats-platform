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
| `observability/` | Business metrics and the request-id filter |
| `admin/` | `java -jar app.jar create-recruiter "Name" email`: the only way to make a recruiter account |
