# ---------------------------------------------------------------------------
# Core service (Spring Boot). Two stages:
#   1. "build"  : a full JDK + Maven compiles the jar
#   2. runtime  : only a small Java runtime + the jar (no compiler, no source code)
# Build:  docker build -t smart-ats/core-service core-service-java
# ---------------------------------------------------------------------------

# ---- 1. build -------------------------------------------------------------
FROM maven:3-eclipse-temurin-21 AS build
WORKDIR /src

# Dependencies first, on their own layer: they only download again when pom.xml changes,
# not on every code change. This makes rebuilds fast.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
# Tests and lint (Checkstyle) run in CI (GitHub Actions), not here, so building the image stays fast.
RUN mvn -B -q package -DskipTests -Dcheckstyle.skip

# ---- 2. runtime -----------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine

# Never run as root: if the app is ever broken into, the attacker is a nobody user.
# Fixed id 10001, the SAME as in the Python image, so both agree on who owns the shared uploads folder.
RUN addgroup -S -g 10001 app && adduser -S -u 10001 -G app app

WORKDIR /app
COPY --from=build /src/target/*.jar app.jar

# Resumes are stored here. docker-compose mounts a shared volume, so Python can read them.
RUN mkdir -p /app/uploads && chown app:app /app/uploads
ENV UPLOAD_DIR=/app/uploads

USER app
EXPOSE 8080 8081
# 8080 = API (published), 8081 = health checks (internal only, not published in docker-compose)
ENTRYPOINT ["java", "-jar", "app.jar"]
