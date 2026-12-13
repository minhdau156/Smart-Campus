# Task 16: Traces through gateway → service → Kafka → consumer - learning note

> Task: [task16.md](../../../tasks/platform/task16.md) · Commit: not committed yet · Date: 2026-12-08

## In one minute
When something is slow or broken, you want to see what happened to **one** request in every app it
touched. This task adds **distributed tracing**. Every app can now start with the
**OpenTelemetry Java agent**, which records each step of a request as a **span** and sends the spans
to an **OTel Collector**. The Collector forwards them to **Tempo**, and **Grafana** shows them as one
timeline. The trace id even crosses Kafka: the producer writes it into a message header, and the
consumer continues the same trace. The `traceId` in every problem JSON answer is now that real
trace id, so support can paste it into Grafana and see the whole story. Tracing is off unless you
turn it on, so builds and tests need no collector.

## The big picture

```mermaid
sequenceDiagram
  participant C as Client
  participant G as gateway
  participant A as core-app
  participant K as Kafka
  participant N as notification-service
  participant O as OTel Collector
  participant T as Tempo
  C->>G: GET /api/v1/platform/ping?emit=true
  G->>A: forward (traceparent header)
  A->>K: publish probe event (traceparent in Kafka header)
  A-->>C: 200 + X-Trace-Id
  K->>N: consume event, same trace continues
  G->>O: spans (OTLP)
  A->>O: spans (OTLP)
  N->>O: spans (OTLP)
  O->>T: spans
```

The trace seen in Tempo (from the check in this task):

```
   0ms gateway               SERVER     GET core
 234ms gateway               CLIENT     GET
 247ms core-app              SERVER     GET /api/v1/platform/ping
 259ms core-app              CLIENT     INSERT platform.outbox_probe
 273ms core-app              CLIENT     INSERT platform.EVENT_PUBLICATION
 557ms core-app              PRODUCER   platform.probe publish
 810ms notification-service  CONSUMER   platform.probe process
 859ms notification-service  CLIENT     INSERT notification.probe_read_model
```

## The files

### `pom.xml` (root)
- **What it does:** three things for the agent.
  1. Pins the agent version: `<opentelemetry-javaagent.version>2.34.0</opentelemetry-javaagent.version>`,
     with the Maven Central link in the version comment.
  2. In `pluginManagement`, sets up `maven-dependency-plugin` (goal `copy`) to put the agent at
     `target/otel/opentelemetry-javaagent.jar`, in the `generate-resources` phase.
  3. Adds the Maven profile `otel`, which turns itself on when the environment variable
     `OTEL_EXPORTER_OTLP_ENDPOINT` exists.
- **Why it exists:** the agent is a jar that Java loads **before** your app (`-javaagent:`). It
  changes classes as they load (Tomcat, Netty, JDBC, Kafka, ...), so they create spans with no
  code changes in our apps.
- **Key lines:**
  ```xml
  <activation>
      <property>
          <name>env.OTEL_EXPORTER_OTLP_ENDPOINT</name>
      </property>
  </activation>
  ...
  <jvmArguments>"-javaagent:${project.build.directory}/otel/opentelemetry-javaagent.jar" -Dotel.service.name=${project.artifactId} -Dotel.metrics.exporter=none -Dotel.logs.exporter=none</jvmArguments>
  ```
  - `env.X` in a profile activation = "this environment variable exists". So
    `OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost:4318 ./mvnw -pl backend/core-app spring-boot:run`
    starts core-app with the agent, and a plain `spring-boot:run` starts it without.
  - `generate-resources` runs before `spring-boot:run` starts the app (that goal first runs the
    build up to `test-compile`), so the agent file is always there.
  - The agent path is in quotes because the repo path (`C:\Smart Campus`) has a space.
  - `otel.service.name` names the app in Tempo (`core-app`, `gateway`, ...). Metrics and logs export
    is off for now (T17/T18 add Prometheus and Loki).

### `backend/*/pom.xml` (core-app, registration-service, notification-service, gateway)
- **What changed:** each app lists `maven-dependency-plugin` in its `<build><plugins>`, which turns
  on the copy from the root pom. Libraries (shared-kernel, platform-starter) do not copy the agent.
- **Like in Maven:** the same "configure in the parent, switch on in the child" pattern as
  `spring-boot-maven-plugin` (T2).

### `infra/docker/spring-app.Dockerfile` and `.dockerignore`
- **What changed:** the image now holds the agent at `/otel/opentelemetry-javaagent.jar`.
  ```dockerfile
  ARG OTEL_AGENT=backend/core-app/target/otel/opentelemetry-javaagent.jar
  COPY ${OTEL_AGENT} /otel/opentelemetry-javaagent.jar
  ```
  It is copied before the app layers, because it rarely changes (layer cache, T15).
  `.dockerignore` lets **one** copy of the agent into the build context: it is the same 26 MB file
  in every app, and four copies would make every build slower.
- **Why:** having the file in the image does nothing by itself. Java loads it only when
  `JAVA_TOOL_OPTIONS` names it (next section).

### `infra/docker-compose.yml`
- **What changed:**
  1. The app containers can turn the agent on.
     ```yaml
     JAVA_TOOL_OPTIONS: -XX:MaxRAMPercentage=75 ${APPS_OTEL_ENDPOINT:+-javaagent:/otel/opentelemetry-javaagent.jar}
     OTEL_EXPORTER_OTLP_ENDPOINT: ${APPS_OTEL_ENDPOINT:-}
     SPRING_PROFILES_ACTIVE: ${APPS_SPRING_PROFILES:-}
     ```
     `${VAR:+text}` is Compose syntax for "if VAR is set and not empty, put `text` here, else
     nothing". So the agent is on only when you start Compose with
     `APPS_OTEL_ENDPOINT=http://otel-collector:4318`. `JAVA_TOOL_OPTIONS` is read by every Java
     process at start, so no change to the image's start command is needed. Each app also gets
     `OTEL_SERVICE_NAME`.
     `APPS_SPRING_PROFILES=dev` turns on the dev probes, which `?emit=true` needs. By default it is
     empty, so the containers still run with no Spring profile, as in T15.
  2. The new profile `observability` with 3 services:
     - `otel-collector` (`otel/opentelemetry-collector-contrib:0.166.0`): receives spans on 4317
       (gRPC) and 4318 (HTTP). Both are published on 127.0.0.1, so apps started with
       `spring-boot:run` can send to `localhost:4318`.
     - `tempo` (`grafana/tempo:3.1.1`): stores the traces. Not published; only Grafana reads it.
     - `grafana` (`grafana/grafana:13.3.3`): the UI at http://localhost:3000. You don't need to log
       in (dev only, 127.0.0.1 only).

### `infra/otel/collector.yaml`
- **What it does:** the Collector's pipeline: **receiver** OTLP → **processor** `batch` (sends spans
  in groups, fewer network calls) → **exporter** `otlp/tempo` (to `tempo:4317`).
- **Why a Collector, and not apps → Tempo directly:** the apps only need to know one address. The
  Collector can later also send metrics and logs elsewhere, sample traces, or add tags, without
  changing any app.

### `infra/tempo/tempo.yaml`
- **What it does:** runs Tempo as one process, listening for OTLP gRPC on 4317 and for queries on
  3200, and storing traces on local disk under `/tmp/tempo`.
- **Why `/tmp`:** Tempo runs as a non-root user that cannot create folders under `/var`. Traces are
  lost when the container is removed, which is fine for dev.

### `infra/grafana/provisioning/datasources/datasources.yaml`
- **What it does:** at startup Grafana creates the "Tempo" datasource (`http://tempo:3200`, uid
  `tempo`), so nobody has to click it together by hand.

### `infra/.env.example`
- **What changed:** two commented lines that show `APPS_OTEL_ENDPOINT` and `APPS_SPRING_PROFILES`.

### `backend/platform-starter/.../trace/TraceIds.java` (new) + `TraceIdFilter`, `MdcTraceIdProvider`, `TraceIdProvider`
- **What it does:** gives the trace id that clients see in `X-Trace-Id` and in problem JSON.
  ```java
  public static String currentOrNew() {
      SpanContext span = Span.current().getSpanContext();
      return span.isValid() ? span.getTraceId() : UUID.randomUUID().toString().replace("-", "");
  }
  ```
  - `Span.current()` comes from `opentelemetry-api`, a new dependency of platform-starter (the API
    only, no SDK). With the agent attached, the agent links this API to its own and
    `Span.current()` is the real request span. Without the agent, the API returns an "invalid"
    span, and we make up an id in the same 32-hex format, as before.
  - `TraceIdFilter` now calls `TraceIds.currentOrNew()` instead of always making up an id. The rest
    stays: the id goes into the MDC (`traceId`) and into `X-Trace-Id`. `MdcTraceIdProvider` uses
    it as a fallback outside a request.
- **Why:** before T16 the `traceId` was random and matched nothing. Now support can search for it in
  Tempo.

### Gateway: `GatewayProblemHandler`, `RateLimitedProblemFilter`, `ProblemJsonWriter`
- **What changed:** they use `TraceIds.currentOrNew()` too, and `ProblemJsonWriter.newTraceId()` is
  gone. A gateway 404, 503, 504 or 429 now carries the gateway span's trace id.

### `OutboxProbeController.java` (core-app, dev/test only)
- **What it does:** a new handler for `GET /api/v1/platform/ping?emit=true` that creates one outbox
  probe. Its event goes over Kafka to notification-service, so one request makes a trace through
  all the steps.
  ```java
  @GetMapping(path = "/api/v1/platform/ping", params = "emit=true")
  Map<String, UUID> pingAndEmit() {
      return Map.of("probeId", probes.create(PING_EMIT_NOTE));
  }
  ```
  `params = "emit=true"` makes Spring pick this handler only when that parameter is there; any
  other ping goes to the normal `PingController`. The class is `@Profile({"dev", "test"})`, so in
  production the handler does not exist and `?emit=true` is a plain ping.

### Tests: `TraceIdsTest`, `TraceIdFilterTest`, `PingEmitTest`, `PingControllerTest`
- `TraceIdsTest`: no span → a new random id each time; an active span → its trace id. A span can be
  made "current" with only the API: `Span.wrap(SpanContext.create(...)).makeCurrent()`.
- `TraceIdFilterTest`: with an active span, the MDC and `X-Trace-Id` hold the span's trace id.
- `PingEmitTest` (`@WebMvcTest`, profile `test`): `?emit=true` creates exactly one probe and returns
  its id; `?emit=false` is a plain ping and creates none. The probe service is replaced by a named
  fake, `RecordingProbeService`, which only records the notes.
- `PingControllerTest`: without the dev handler, `?emit=true` is a plain ping.

## Decisions and why
- **The Java agent, not code changes.** The spec says "OTel Java agent in every app". It traces
  HTTP, JDBC and Kafka with no changes to our code, and it puts the trace context into Kafka headers
  (spec D4: `traceparent` travels in headers, not in the payload).
- **Off by default.** Builds, tests and normal runs must not need a collector. The Maven profile and
  the Compose variable turn the agent on only when asked.
- **Versions:** agent 2.34.0, Collector contrib 0.166.0, Tempo 3.1.1, Grafana 13.3.3. These were the
  newest releases when the task ran.
- **API only in platform-starter (no SDK).** The agent brings the SDK. If the app shipped its own
  SDK as well, there would be two tracing systems in one process.
- **`APPS_SPRING_PROFILES`.** The task wants the `emit` trace in container mode too, but `emit` is
  dev-only and the containers have no profile (T15). An optional variable, empty by default, keeps
  the T15 behavior and still allows the check.
- **Only traces from the agent for now** (`OTEL_METRICS_EXPORTER=none`, `OTEL_LOGS_EXPORTER=none`).
  The Collector has only a traces pipeline; T17/T18 add metrics and logs.

## Problems we hit
- **`?emit=false` gave 400 in the first test.** In a `@WebMvcTest` that loaded only the probe
  controller, Spring found a handler for the path but its `emit=true` condition did not match. So
  it answered 400 "bad request" instead of using `PingController`. Fix: load all controllers in the
  test slice, like in the real app, and expect a plain ping.
- **No Kafka step in container mode.** The containers run without the dev profile, so
  `?emit=true` was a plain ping. Fix: `APPS_SPRING_PROFILES` (see Decisions).

## How we checked it works
- RED → GREEN: `TraceIdsTest` and the new `TraceIdFilterTest` case did not compile before
  `TraceIds` existed. `PingEmitTest` did not compile before the handler existed. All pass now.
- Observability stack: `docker compose -f infra/docker-compose.yml --profile observability up -d --wait`.
  Tempo logged "Tempo started", the Collector "Everything is ready", and
  `curl localhost:3000/api/datasources/uid/tempo/health` → `"Data source is working"`.
- Mode 1: 4 apps with `OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost:4318 ./mvnw -pl backend/<app> spring-boot:run`.
  `curl -i "localhost:8080/api/v1/platform/ping?emit=true"` → `X-Trace-Id: 35a17bab50b3cbf5a98369cd59d9e900`.
  Tempo returned that trace with 13 spans from gateway, core-app and notification-service,
  including `platform.probe publish` and `platform.probe process`.
- Problem JSON: `/api/v1/platform/nope` (core-app 404) and `/nope` (gateway 404) → both `traceId`s
  found in Tempo.
- Mode 2: `APPS_SPRING_PROFILES=dev APPS_OTEL_ENDPOINT=http://otel-collector:4318 docker compose ... --profile apps --profile observability up -d --build --wait`
  → trace `e019fc71690fd2527f0daa55bd819e84`, the same 13 spans. A registration-service 404's
  `traceId` was also found.
- Default containers (no variables): `JAVA_TOOL_OPTIONS` has no agent, there is no profile, and
  `MODE=compose bash infra/smoke.sh` → all checks passed.
- `./mvnw verify` with no collector and no OTel variable → `BUILD SUCCESS`, all 7 modules.

## Words to know
| Word | Meaning in simple words |
|---|---|
| Trace | The full story of one request across all apps, under one trace id. |
| Span | One step in a trace (an HTTP call, a SQL query, a Kafka send), with start time and length. |
| Trace id | 32 hex characters shared by all spans of one trace. |
| OpenTelemetry (OTel) | An open standard and set of tools for traces, metrics and logs. |
| Java agent | A jar that Java loads before the app (`-javaagent:`) to change classes as they load. |
| OTLP | OpenTelemetry Protocol: how spans are sent (gRPC on 4317, HTTP on 4318). |
| Collector | A middleman that receives telemetry, processes it, and forwards it. |
| Tempo | Grafana's storage for traces. |
| `traceparent` | The W3C header that carries the trace id from one app to the next (HTTP or Kafka header). |
| MDC | A per-thread map the logger can print with each line (here: `traceId`). |
| Maven profile activation | A rule that turns a Maven profile on by itself, e.g. when an env variable exists. |

## Test yourself
1. Why does the app depend on `opentelemetry-api` but not on the OTel SDK?
2. How does the trace continue from core-app into notification-service, although they only share a
   Kafka topic?
3. Why is `TraceIds.currentOrNew()` still able to give an id when no agent is attached?
4. Why do the apps send spans to the Collector and not straight to Tempo?
5. Why does `?emit=true` do nothing special in production?

<details>
<summary>Answers</summary>

1. The agent brings its own SDK and links the app's API calls to it. An SDK in the app too would
   mean two tracing systems in one process. Without the agent, the API alone is a safe no-op.
2. The agent's Kafka producer code writes the trace context into the message's `traceparent`
   header. The consumer code reads it and starts its span as a child of the same trace.
3. Without the agent, `Span.current()` returns an invalid span, and the method then makes up a
   random id in the same format. Clients always get a `traceId`.
4. Apps only need one address, and the Collector can batch, filter or forward to other tools later
   (metrics, logs) without changing any app.
5. Its handler lives in a `@Profile({"dev", "test"})` controller. In production that controller is
   not created, so the request goes to the normal `PingController`, which ignores the parameter.
</details>

## Learn more
- [OpenTelemetry Java agent](https://opentelemetry.io/docs/zero-code/java/agent/) - what the agent instruments and how to attach it.
- [Java agent configuration](https://opentelemetry.io/docs/zero-code/java/agent/configuration/) - `otel.service.name`, `OTEL_EXPORTER_OTLP_ENDPOINT`, exporters.
- [OpenTelemetry Collector configuration](https://opentelemetry.io/docs/collector/configuration/) - receivers, processors, exporters, pipelines.
- [Grafana Tempo documentation](https://grafana.com/docs/tempo/latest/) - setting up Tempo and querying traces.
- [Grafana provisioning](https://grafana.com/docs/grafana/latest/administration/provisioning/) - datasources from files.
- [W3C Trace Context](https://www.w3.org/TR/trace-context/) - the `traceparent` header format.
- [Maven profiles: activation](https://maven.apache.org/guides/introduction/introduction-to-profiles.html) - turning a profile on by an environment variable.
- [Docker Compose interpolation](https://docs.docker.com/reference/compose-file/interpolation/) - `${VAR:-default}` and `${VAR:+replacement}`.
- [Spring MVC request mapping: parameter conditions](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-requestmapping.html#mvc-ann-requestmapping-params-and-headers) - `params = "emit=true"`.
