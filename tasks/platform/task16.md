# T16: Traces through gateway → service → Kafka → consumer

> Module `platform` · Phase 4: Observability · [All tasks](../todo.md) · [Spec](../../SPEC-platform.md) · [Plan](../plan.md)
> [← T15](task15.md) · [T17 →](task17.md)

`Scope M · Depends on: Checkpoint C · Closes: B1`

**Goal:** one request can be followed across every app and through Kafka in Grafana/Tempo.

**Subtasks**
- [x] **16.1** Pin the OpenTelemetry Java agent version in the root `pom.xml` `<properties>`, and download it to `target/otel/` with `maven-dependency-plugin` (`copy` goal).
- [x] **16.2** In the root `pom.xml`, add a profile that is active only when the `OTEL_EXPORTER_OTLP_ENDPOINT` env var is set and adds `-javaagent` to `spring-boot:run`, and set `service.name` per app.
- [x] **16.3** Copy the agent into the image in the Dockerfile. In the `apps` profile, enable it through `JAVA_TOOL_OPTIONS` when the observability endpoint is set.
- [x] **16.4** Add Compose profile `observability`:
  - an OTel Collector (OTLP in → Tempo out);
  - Tempo;
  - Grafana with the Tempo datasource provisioned.
- [x] **16.5** Add `?emit=true` to core-app ping (`dev` profile only). It publishes a probe event, which notification-service consumes.
- [x] **16.6** Switch the starter's `traceId` provider to the current span's trace id, falling back to a generated id when no agent is attached.
- [x] **16.7** Manual: call `ping?emit=true` through :8080 in both run modes, find the trace in
  Tempo, and look up a problem response's `traceId`.

**Done when**
- [x] One trace shows gateway → core-app → Kafka produce → notification-service consume, in both run modes
- [x] A problem JSON `traceId` can be found in Tempo
- [x] Builds and tests still pass with no collector running

**Verify**
- [x] Step 16.7 was observed, with the trace id noted in the PR
- [x] `./mvnw verify` passes with observability off

**Files:** `infra/docker-compose.yml`, `infra/otel/collector.yaml`, `infra/grafana/provisioning/datasources/datasources.yaml`, `infra/docker/spring-app.Dockerfile`, root `pom.xml`

---

## Definition of Done (applies to every task)

`./mvnw verify` is green (plus the frontend checks, if touched). No new suppressions and no
disabled tests. If a decision changed, the spec was updated first. The spec's success-criterion
ids that this task closes are ticked in [SPEC-platform.md](../../SPEC-platform.md).
