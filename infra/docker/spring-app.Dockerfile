# One image recipe for all 4 Spring Boot apps (core-app, registration-service,
# notification-service, gateway). Build the jars first: ./mvnw package -DskipTests
#
#   docker build -f infra/docker/spring-app.Dockerfile \
#     --build-arg JAR_FILE=backend/core-app/target/core-app-*.jar .
#
# The build context is the repo root; .dockerignore sends only the app jars.

ARG JRE_IMAGE=eclipse-temurin:21.0.13.1_2-jre-noble

# --- Stage 1: split the Boot jar into layers -------------------------------------------------
FROM ${JRE_IMAGE} AS extract
ARG JAR_FILE
WORKDIR /build
COPY ${JAR_FILE} application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# --- Stage 2: the runtime image --------------------------------------------------------------
FROM ${JRE_IMAGE}
RUN groupadd --system campus && useradd --system --gid campus --no-create-home campus
# OpenTelemetry Java agent (the same file for every app, version pinned in the root pom).
# Off unless JAVA_TOOL_OPTIONS adds -javaagent:/otel/opentelemetry-javaagent.jar (Compose does
# that when APPS_OTEL_ENDPOINT is set). It rarely changes, so it comes before the app layers.
ARG OTEL_AGENT=backend/core-app/target/otel/opentelemetry-javaagent.jar
COPY ${OTEL_AGENT} /otel/opentelemetry-javaagent.jar
WORKDIR /application
# Rarely-changing layers first, so a code-only change rebuilds only the last COPY.
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER campus
ENTRYPOINT ["java", "-jar", "application.jar"]
