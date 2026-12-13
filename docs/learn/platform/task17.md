# Task 17: JSON logs with trace ids → Loki - learning note

> Task: [task17.md](../../../tasks/platform/task17.md) · Commit: not committed yet · Date: 2026-12-13

## In one minute

Task 16 let us follow one request across all apps as a **trace** in Tempo. But a trace only shows
*timing*. The details of what happened are in the **log lines**. This task connects the two.
First, every app now writes each log line as one JSON object, with the request's `traceId` and
`spanId` in it. Second, the apps also send their logs to **Loki**, a log database. Third, Grafana
links both ways: from a trace you open its logs, and from a log line you open its trace. When
something breaks, you can now go from "this request was slow" to "this is what it logged", in one click.

```mermaid
flowchart LR
  A1["A1 App<br/>logback + OTel agent"] -->|OTLP logs| C1["C1 OTel Collector<br/>logs pipeline"]
  A1 -->|OTLP spans| C1
  C1 -->|/otlp| L1["L1 Loki<br/>stores logs, trace_id as metadata"]
  C1 -->|OTLP| T1["T1 Tempo<br/>stores traces"]
  G1["G1 Grafana<br/>Explore"] --> L1
  G1 --> T1
  A1 -->|stdout| S1["S1 Console<br/>one JSON line per log"]
```

## The files

### `backend/platform-starter/src/main/resources/campus-platform-defaults.yml`
- **What it does:** turns on Spring Boot's **structured logging** (each log line is a JSON object)
  for every app, because every app gets this file from platform-starter.
- **Why it exists:** a plain-text line like `INFO ... seat reserved` is easy for people to read but
  hard for machines to search. In JSON each piece is a named field, so a tool can search
  "all lines where `traceId` = X". Spec B2 asks for this.
- **Key lines:**
  ```yaml
  logging:
    structured:
      format:
        console: logstash
  ```
  `logstash` is one of the JSON formats that Boot has built in. It puts every **MDC** entry at the
  top level of the JSON. The MDC (mapped diagnostic context) is a small per-thread map that the
  logger adds to each line. So `traceId` and `spanId` become plain JSON fields. A real line:
  `{"message":"initializing Kafka metrics collector", ..., "traceId":"1cd5…","spanId":"16e2…"}`.
- **Like in ...:** a shared parent `pom.xml` in Maven, but for application settings. One place,
  every app inherits it, and an app can still override it.

### `backend/platform-starter/src/test/java/edu/campus/starter/config/StructuredLogsTest.java` (new)
- **What it does:** two tests. Each one starts a tiny empty Spring app, puts a `traceId` and a
  `spanId` in the MDC, writes one log line, and reads the console output (Boot's
  `OutputCaptureExtension` records everything printed).
  - `appLog_insideARequest_isOneJsonLineWithTraceIdAndSpanId`: parses the line as JSON and checks
    the `message`, `traceId` and `spanId` fields.
  - `appLog_inMavenTestRun_isPlainText`: checks that the line is **not** JSON in a Maven test run.
- **Why it exists:** it proves 17.1 and 17.2. Both tests were written first and failed (the first
  saw plain text, the second saw JSON), then the settings made them pass.
- **Key lines:** the JSON test must behave like a real app, so it removes the Maven test setting
  for a moment and puts it back afterwards:
  ```java
  String formatSetByMaven = System.clearProperty(FORMAT_PROPERTY);
  try { startAppAndLogInsideARequest("seat reserved"); }
  finally { if (formatSetByMaven != null) System.setProperty(FORMAT_PROPERTY, formatSetByMaven); }
  ```

### `pom.xml` (root)
- **What it does:** two changes.
  1. Surefire (unit tests) and failsafe (integration tests) now pass the Java system property
     `logging.structured.format.console` with a blank value.
  2. The `otel` profile (tracing for `spring-boot:run`) now tells the agent to export logs too,
     and to name its MDC keys `traceId` and `spanId`.
- **Why it exists:** (1) A system property wins over the starter defaults. A blank format means
  "no structured format", so Boot falls back to the normal plain-text pattern. Test output stays
  readable. (2) Without it, local `spring-boot:run` would send spans but no logs.
- **Key lines:**
  ```xml
  <systemPropertyVariables combine.children="append">
      <logging.structured.format.console> </logging.structured.format.console>
  </systemPropertyVariables>
  ```
  `combine.children="append"` keeps other system properties (for example the `export-openapi`
  profile's `openapi.export`) instead of replacing the list.
  ```
  -Dotel.logs.exporter=otlp -Dotel.instrumentation.common.logging.trace-id-key=traceId
  -Dotel.instrumentation.common.logging.span-id-key=spanId
  ```

### `infra/docker-compose.yml`
- **What it does:** adds the `loki` service (image `grafana/loki:3.7.11`) to the `observability`
  profile. The Collector and Grafana now wait for it to start (`depends_on`). The shared app settings
  (`x-spring-app-env`) now export logs and set the MDC key names.
- **Why it exists:** Loki is where the logs are stored and searched.
- **Key lines:**
  ```yaml
  OTEL_LOGS_EXPORTER: otlp
  OTEL_INSTRUMENTATION_COMMON_LOGGING_TRACE_ID_KEY: traceId
  OTEL_INSTRUMENTATION_COMMON_LOGGING_SPAN_ID_KEY: spanId
  ```
  These are the same agent settings as in the pom, written as environment variables
  (upper case, `_` instead of `.` and `-`). By default the agent writes `trace_id` and `span_id`
  into the MDC. We rename them so that they match the `traceId` name that `TraceIdFilter`
  (Task 16) already uses. These settings only matter when the agent is on (`APPS_OTEL_ENDPOINT` set).

### `infra/loki/loki.yaml` (new)
- **What it does:** the Loki config: one process, data on the container's own disk, no login.
- **Why it exists:** Loki needs to know where to store data and which index format (the
  **schema**) to use. This is the smallest setup for a dev machine.
- **Key lines:**
  - `schema: v13` with `store: tsdb`: the index format current Loki versions expect.
  - `allow_structured_metadata: true`: lets Loki keep extra fields per line, such as `trace_id`,
    without making them **labels**. A label is an indexed tag (like `service_name`). Too many
    different label values make Loki slow, and every trace id is different. So trace ids belong
    in structured metadata, not in labels.
  - `analytics.reporting_enabled: false`: Loki does not send usage statistics to Grafana Labs.

### `infra/otel/collector.yaml`
- **What it does:** adds a `logs` pipeline next to the `traces` pipeline: receive OTLP, batch,
  send to Loki.
- **Why it exists:** the apps send everything to one place (the Collector). The Collector decides
  where each kind of data goes.
- **Key lines:**
  ```yaml
  otlphttp/loki:
    endpoint: http://loki:3100/otlp
  ```
  Loki 3 accepts OTLP itself at `/otlp`, so we use the normal `otlphttp` exporter. There is no
  Loki-specific exporter. The part after `/` is only a name.

### `infra/grafana/provisioning/datasources/datasources.yaml`
- **What it does:** adds the Loki datasource and the two links.
- **Why it exists:** the links are the goal of the task ("trace → logs" and "logs → trace").
- **Key lines:**
  - Trace → logs (on the Tempo datasource):
    ```yaml
    tracesToLogsV2:
      datasourceUid: loki
      customQuery: true
      query: '{service_name=~".+"} | trace_id="$${__trace.traceId}"'
    ```
    The query means: "from every service, keep the lines whose `trace_id` is this trace's id".
    We use a custom query because the trace id is in structured metadata, not in the log text.
    The built-in "filter by trace id" option searches the log *text*.
  - Logs → trace (on the Loki datasource): a **derived field** named `traceId` takes the
    `trace_id` field of a log line and turns it into a "View trace" link to Tempo.
  - `$$`: Grafana reads `$NAME` and `${NAME}` in provisioning files as environment variables.
    `$$` writes a real `$`, so Grafana keeps `${__trace.traceId}` for the link to fill in.

### `SPEC-platform.md`, `tasks/platform/task17.md`, `tasks/plan.md`, `tasks/todo.md`
- **What they do:** B2 is ticked, with a note on what was observed (trace id, line count). All
  Task 17 boxes are ticked.

## Decisions and why

- **`logstash` format, not `ecs`.** Both are built into Boot. `logstash` puts MDC entries at the
  top level, so the fields are exactly `traceId` and `spanId`, as the task asks.
- **Plain text in tests through a Maven system property.** Other options: (a) switch on the
  `test` profile: rejected, because many unit tests (for example `@WebMvcTest` slices and the
  gateway tests) do not turn on that profile. (b) A `logback-test.xml` in every module: rejected,
  because it is five copies of the same file. One setting in the root pom covers all modules.
  Downside: tests started from the IDE (not through Maven) still print JSON.
- **Logs go to Loki over OTLP from the agent, not by reading container output.** The agent
  already runs in every app and already talks to the Collector. It sends each log record with its
  trace id and span id as real fields. Reading `docker logs` would need another collector part
  and JSON parsing.
- **Agent key names changed to `traceId`/`spanId`.** One name for the same thing everywhere:
  the MDC from `TraceIdFilter`, the JSON console line, and the task's wording.
- **Loki 3.7.11.** This was the newest stable release on GitHub (2026-11-27), and the Docker Hub tag
  exists. It is pinned, like every other image here.

## Problems we hit

- **Docker was not running** at the first `./mvnw verify`. All unit tests passed, but the
  Testcontainers integration tests failed with "Could not find a valid Docker environment".
  After Docker Desktop was started, the full build passed.
- **Clicking inside Grafana's split view** (trace on the left, logs on the right) did not work
  from the browser tool, because the elements were off screen. Opening the Loki query alone,
  then the "View trace" link address, showed the same result.

## How we checked it works

- `./mvnw -pl backend/platform-starter -am test -Dtest=StructuredLogsTest`: first both tests
  failed (red), then both passed (green).
- `./mvnw verify`: BUILD SUCCESS for all 7 modules. The test output is plain text.
- With `APPS_OTEL_ENDPOINT=http://otel-collector:4318 APPS_SPRING_PROFILES=dev`:
  `docker compose -f infra/docker-compose.yml --profile apps --profile observability up -d --build --wait`,
  then `GET http://localhost:8080/api/v1/platform/ping?emit=true` gave trace id
  `1cd5628a1cf7564813ee1bab9e9342c5`.
  - `docker logs smart-campus-core-app-1`: single-line JSON with that `traceId` and a `spanId`.
  - Loki query `{service_name=~".+"} | trace_id="1cd5…"`: 6 core-app lines.
  - Grafana: the trace's "Related logs" button opened those 6 lines. A line's "View trace" link
    opened the same 13-span trace (gateway → core-app → Kafka → notification-service).
- Not checked: the same steps with `spring-boot:run` (the `otel` Maven profile).

## Words to know

| Word | Meaning in simple words |
|---|---|
| Structured logging | Each log line is data (JSON with named fields), not only a sentence. |
| MDC | A per-thread map of extra values that the logger adds to every line, for example `traceId`. |
| Loki | A database for log lines, made by Grafana Labs. You search it with LogQL. |
| Label (Loki) | An indexed tag on a log stream, such as `service_name`. Keep the number of different values small. |
| Structured metadata (Loki) | Extra fields on each line that are stored but not indexed as labels. Good for ids. |
| OTLP | The OpenTelemetry protocol. One format for sending spans, logs and metrics. |
| Derived field (Grafana) | A rule that turns a value in a log line into a link, here to Tempo. |
| Datasource provisioning | Grafana reads datasource settings from a YAML file at startup, so nobody clicks them in by hand. |

## Test yourself

1. Why is the trace id kept in Loki's structured metadata and not as a label?
2. Why does a blank system property give plain text, even though the starter sets `logstash`?
3. Why did we rename the agent's MDC keys from `trace_id` to `traceId`?
4. The "trace → logs" link uses a custom query. What would go wrong with a plain text search for the trace id?
5. Only core-app lines were found for the trace, but the trace has 3 services. Is that a bug?

<details>
<summary>Answers</summary>

1. Every request has a new trace id, so a label would create a new stream for each request.
   Loki gets slow with many label values. Structured metadata is stored per line without that cost.
2. Java system properties come before the starter defaults (the defaults have the lowest priority).
   Boot uses the structured format only when the value is not empty. Otherwise it uses the normal pattern.
3. So that the same field has the same name everywhere: in `TraceIdFilter`'s MDC entry, in the
   JSON console line, and in the task. Searches and readers then need only one name.
4. Logs sent over OTLP keep the trace id as a separate field. The log text is only the
   message. A text search for the id would find nothing.
5. No. The gateway and notification-service wrote no log lines while handling this request. Only
   core-app logged (the Kafka producer start-up lines). Lines that are written inside a request get the id.
</details>

## Learn more

- [Spring Boot: Structured logging](https://docs.spring.io/spring-boot/reference/features/logging.html#features.logging.structured): the built-in JSON formats and the `logging.structured.format.console` setting.
- [Loki: Ingesting logs with OpenTelemetry](https://grafana.com/docs/loki/latest/send-data/otel/): the `/otlp` endpoint and how OTLP fields become labels or structured metadata.
- [Loki: Structured metadata](https://grafana.com/docs/loki/latest/get-started/labels/structured-metadata/): why ids belong here and not in labels.
- [Grafana: Tempo trace to logs](https://grafana.com/docs/grafana/latest/datasources/tempo/configure-tempo-data-source/#trace-to-logs): the `tracesToLogsV2` settings and custom queries.
- [Grafana: Loki derived fields](https://grafana.com/docs/grafana/latest/datasources/loki/configure-loki-data-source/#derived-fields): turning a log field into a link.
- [OpenTelemetry Java agent: logger MDC instrumentation](https://opentelemetry.io/docs/zero-code/java/agent/instrumentation/#logger-mdc-instrumentation): the MDC keys the agent adds.
