# ──────────────── BUILD STAGE ────────────────
FROM maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS build
ARG WORK_DIR
WORKDIR /app

# Copy project files
COPY ${WORK_DIR}/pom.xml ./pom.xml
COPY ${WORK_DIR}/src ./src

# Build the project
RUN mvn -B -f /app/pom.xml package

# ─────────────── RUNTIME STAGE ───────────────
FROM eclipse-temurin:25-jre

WORKDIR /opt/egov

# Copy artifact from the build stage
COPY --from=build /app/target/*.jar ./application.jar

USER 65532:65532

# JAVA_OPTS comes from the Helm chart
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar application.jar"]
