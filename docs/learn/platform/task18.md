# Task 18: Metrics, dashboard, alerts - learning note

> Task: [task18.md](../../../tasks/platform/task18.md) · Commit: not committed yet · Date: 2026-12-13

## In one minute

Task 16 gave us **traces** (the path of one request) and Task 17 gave us **logs** (what each app
wrote). Both answer questions about *one* request. This task adds **metrics**: numbers measured
all the time, like "requests per second" or "heap memory used". With metrics you can see the
health of the *whole* platform at a glance. Every app now offers its numbers at
`/actuator/prometheus`. **Prometheus** reads them every 15 seconds and checks two **alert rules**.
A Grafana dashboard called "Platform overview" draws them. We also needed a new number, Kafka
consumer lag *in seconds*, which Kafka does not give us. We built it ourselves in platform-starter.

```mermaid
flowchart LR
  A1["A1 4 apps<br/>/actuator/prometheus"] -->|scrape every 15 s| P1["P1 Prometheus<br/>stores numbers, checks alerts.yml"]
  K1["K1 Kafka listener<br/>ConsumerRecordAgeMeter"] -->|gauge| A1
  P1 -->|PromQL| G1["G1 Grafana<br/>Platform overview dashboard"]
  P1 -->|firing alerts| U1["U1 Prometheus UI<br/>localhost:9090/alerts"]
```

## The files

### `backend/platform-starter/pom.xml`
- **What it does:** adds `micrometer-registry-prometheus` as a normal (not optional) dependency.
- **Why it exists:** **Micrometer** is the metrics library inside Spring Boot. It collects numbers,
  but it needs a "registry" for each monitoring system to show them. The Prometheus registry
  writes them in Prometheus text format. Without this jar, `/actuator/prometheus` does not exist.
  Because it is not optional, all 4 apps get it just by using platform-starter.
- **Like in Maven:** an optional dependency is "compile against it, but don't pass it on". A
  normal one is passed on to every module that depends on the starter.

### `backend/platform-starter/src/main/resources/campus-platform-defaults.yml`
- **What it does:** three new default settings for every app.
- **Key lines:**
  ```yaml
  management:
    endpoints.web.exposure.include: health, info, prometheus   # (nested in the file)
    metrics:
      tags:
        application: ${spring.application.name}
      distribution:
        percentiles-histogram:
          "[http.server.requests]": true
  ```
  - `include: ... prometheus` makes the endpoint reachable over HTTP. Actuator hides most
    endpoints by default.
  - `tags.application` adds `application="core-app"` (etc.) to *every* metric, so dashboards and
    alerts can group numbers by app.
  - `percentiles-histogram` makes Micrometer count requests in time **buckets** ("faster than
    5 ms", "faster than 10 ms", ...). Prometheus needs these buckets to work out the **p95**.
  - The square brackets keep `http.server.requests` as *one* map key. Without them, Spring would
    read the dots as more levels of nesting.

### `backend/*/src/main/resources/application.yml` (core-app, registration-service, notification-service, gateway)
- **What it does:** removes the old `exposure.include: health, info` block from each app.
- **Why:** the starter's defaults have the *lowest* priority. An app's own setting always wins.
  If the apps kept `health, info`, the starter's `prometheus` would never take effect. Now the
  setting lives in one place.

### `backend/platform-starter/src/main/java/edu/campus/starter/metrics/ConsumerRecordAgeMeter.java`
- **What it does:** measures Kafka consumer lag in **seconds**.
- **Why it exists:** the Architecture's alert says "lag over 30 s". Kafka's own client metric
  (`records-lag`) counts *unread messages*, not seconds. You asked for an in-app metric instead of
  an extra exporter container (decision 18.3).
- **How it works:** it is a Spring Kafka **RecordInterceptor**. Spring calls it for every record,
  just before the `@KafkaListener` method runs. It keeps the record's Kafka timestamp (the time the
  record was written) per consumer group and topic. The gauge value is "now minus that
  timestamp", worked out again at every scrape.
- **Key lines:**
  ```java
  GroupTopic key = new GroupTopic(String.valueOf(KafkaUtils.getConsumerGroupId()), record.topic());
  lastRecordTimes.computeIfAbsent(key, this::registerGauge).set(record.timestamp());
  ```
  `KafkaUtils.getConsumerGroupId()` gives the group of the listener thread that is running now.
  `computeIfAbsent` registers one gauge the first time it sees a group and topic pair, then only
  updates the stored time.
  ```java
  return (registry.config().clock().wallTime() - epochMillis.get()) / 1000.0;
  ```
  It uses the registry's clock, not `System.currentTimeMillis()`, so the test can replace the clock.
- **The catch:** on a quiet topic no new record arrives, so the age grows too. That is not lag.
  This is why the alert also needs unread messages above 0 (see `alerts.yml`).

### `backend/platform-starter/src/main/java/edu/campus/starter/metrics/ConsumerMetricsAutoConfiguration.java` and `META-INF/spring/...AutoConfiguration.imports`
- **What it does:** creates the `ConsumerRecordAgeMeter` bean in every app that has Spring Kafka
  and a `MeterRegistry`. The new line in the `.imports` file tells Spring Boot this
  auto-configuration exists.
- **Key lines:**
  ```java
  @AutoConfiguration(afterName = "...CompositeMeterRegistryAutoConfiguration")
  @ConditionalOnBean(MeterRegistry.class)
  ...
  @ConditionalOnMissingBean(RecordInterceptor.class)
  ```
  `afterName` makes it run after Boot has created the registry, so `@ConditionalOnBean` can see
  it. `@ConditionalOnMissingBean` steps aside if an app ever defines its own interceptor. Boot's
  Kafka listener factory picks up a single `RecordInterceptor` bean by itself. We checked this in
  the Boot 4.1.3 jar (`KafkaAnnotationDrivenConfiguration` takes an `ObjectProvider<RecordInterceptor>`).

### `backend/platform-starter/src/test/java/edu/campus/starter/metrics/ConsumerRecordAgeMeterTest.java`
- **What it does:** 6 unit tests with a fake clock (`MockClock`) and an in-memory
  `SimpleMeterRegistry`. They check: a record 10 s old gives 10 s; the age grows when time passes;
  a newer record replaces an older one; two topics get two gauges; a record with no timestamp adds
  no gauge; the record passes through unchanged.
- **Why a fake clock:** with the real clock, "10 seconds" would change while the test runs.

### `backend/platform-starter/src/test/java/edu/campus/starter/config/PlatformDefaultsTest.java`
- **What it does:** new test `addsTheMetricsDefaults`. It checks that the three settings above
  are in the defaults, and that `${spring.application.name}` turns into the app's name.

### `backend/notification-service/src/test/java/.../NotificationApplicationIT.java` and `ProbeListenerIT.java`
- **What they do:** end-to-end proof in a real app, with real Postgres and Kafka (Testcontainers).
  - `prometheusEndpointHasRequestLatencyBuckets`: after one ping, `/actuator/prometheus` contains
    `http_server_requests_seconds_bucket{` and `application="notification-service"`.
  - `aProcessedRecordShowsItsAgeOnThePrometheusEndpoint`: sends a probe event to Kafka, waits until
    it is saved, then finds `campus_kafka_consumer_record_age_seconds{...group="notification.probe"...}`.
    This proves the whole chain: auto-configuration → Boot's listener factory → interceptor → gauge
    → Prometheus format.
- **Name change:** Micrometer writes `campus.kafka.consumer.record.age` with unit `seconds`. In
  Prometheus that becomes `campus_kafka_consumer_record_age_seconds` (dots become `_`, and the unit
  is added at the end).

### `infra/prometheus/prometheus.yml`
- **What it does:** tells Prometheus what to read and how often.
- **Key lines:** two **jobs** (target sets), both with `metrics_path: /actuator/prometheus`:
  - `apps-local`: `host.docker.internal:8080..8083`, for apps started with `spring-boot:run`.
    `host.docker.internal` is the name a container uses to reach your own computer.
  - `apps-container`: `gateway:8080`, `core-app:8081`, ..., for the Compose `apps` profile.
    Inside Compose, a service name works as a host name.
  Only one set is UP at a time. The other shows DOWN, and that is expected.

### `infra/prometheus/alerts.yml`
- **What it does:** the two Arch §8 alert rules.
- **Key lines:**
  ```yaml
  max by (application, group) (campus_kafka_consumer_record_age_seconds) > 30
  and on (application)
  max by (application) (kafka_consumer_fetch_manager_records_lag) > 0
  ```
  "Older than 30 s" AND "there are unread messages". `and on (application)` joins the two sides
  by app. `for: 1m` means the condition must hold for 1 minute before the alert fires.
  ```yaml
  sum by (application) (rate(http_server_requests_seconds_count{status=~"5..", uri!~"/actuator.*"}[5m]))
  / sum by (application) (rate(http_server_requests_seconds_count{uri!~"/actuator.*"}[5m])) > 0.01
  ```
  The share of 5xx answers over 5 minutes, per app. Actuator calls (scrapes, health checks) are
  left out. Otherwise thousands of healthy scrapes would hide real errors.
- **Not yet:** nothing sends the alerts anywhere (no Alertmanager). You see them at
  `localhost:9090/alerts`.

### `infra/grafana/dashboards/platform-overview.json`
- **What it does:** the "Platform overview" dashboard with 6 panels: request rate, p95 per route,
  5xx rate, 429 rate, JVM heap, and Kafka consumer lag.
- **Key ideas:**
  - p95: `histogram_quantile(0.95, sum by (application, uri, le) (rate(..._bucket[...])))`. `le`
    ("less or equal") is the bucket edge. Prometheus works out the p95 from the bucket counts.
  - "Always show data": `(errors or 0 * all) / all`. When there are no errors, the `errors` series
    does not exist at all, and the panel would say "No data". `or 0 * all` puts a 0 series there instead.
  - The **Mode** variable (`$job`): every query filters on `job="$job"`. It picks the target set
    with the most apps UP. See "Problems we hit" for why.
  - `custom.axisSoftMax: 0.05` on the 5xx panel keeps the axis at 0–5% when all values are 0.

### `infra/grafana/provisioning/dashboards/dashboards.yaml`
- **What it does:** tells Grafana to load every JSON file in `/var/lib/grafana/dashboards` at
  startup, into the folder "Smart Campus".
- **Why:** **provisioning** = the dashboard is a file in git, not something clicked together in
  the UI and then lost.

### `infra/grafana/provisioning/datasources/datasources.yaml`
- **What it does:** adds the Prometheus datasource with `uid: prometheus`. The dashboard panels
  point to that uid.

### `infra/docker-compose.yml`
- **What it does:** adds the `prometheus` service (image `prom/prometheus:v3.17.0`, profile
  `observability`, port `127.0.0.1:9090`). It also mounts `./grafana/dashboards` into Grafana and
  lets Grafana start after Prometheus.
- **Key line:** `extra_hosts: "host.docker.internal:host-gateway"`. Docker Desktop knows this name
  already. Linux Docker needs this line to know it.

### Task and plan files (`tasks/platform/task18.md`, `tasks/todo.md`, `tasks/plan.md`, `SPEC-platform.md`)
- Boxes ticked. The 18.3 decision is written in the task file, in the plan's "Open questions",
  and in spec B3.

## Decisions and why

| Decision | Options | Why this one |
|---|---|---|
| Lag in seconds from an in-app gauge (18.3) | in-app gauge; lag-exporter container; count messages instead | Your choice. No extra container to pin and run. The cost: it is an estimate made inside the app, and it can see only groups that have received at least one record. |
| Alert = age > 30 s **and** unread > 0 | age alone | The age alone also grows on a quiet topic, which would give false alarms. |
| `records-lag`, not `records-lag-max` | both exist | `records-lag-max` is a max over a recent time window. It is NaN while the consumer is idle, and then the alert could never match. |
| Exposure set once in the starter | add `prometheus` in each app's yml | One place to change. The apps' own setting would have overridden the starter. |
| Dashboard "Mode" variable | show both target sets; drop one set | Both sets are needed (two run modes). Showing both counts the gateway twice. |
| Prometheus `v3.17.0` | `latest`, older 3.x | Latest stable tag on Docker Hub on 2026-12-13. The project rule is that every image is pinned. |

## Problems we hit

1. **Docker Desktop was not running.** The integration tests failed with "Could not find a valid
   Docker environment". We started Docker Desktop and ran them again. Because of this, the 2 new
   ITs were not seen failing *before* the change. The unit tests were.
2. **`NoClassDefFoundError: EventRouting` in core-app.** Old compiled test classes in
   `core-app/target`. `clean` fixed it. It was not caused by this task's code.
3. **`records-lag-max` was NaN.** The "unread messages" query showed nothing. We switched to
   `records-lag` (the latest count per partition), which reads 0.
4. **Gateway counted twice.** In container mode, `host.docker.internal:8080` (the `apps-local`
   job) also reaches the gateway container through its published port. Fixed with the dashboard's
   Mode variable. The alerts are safe as they are: the 5xx rule is a ratio (twice the errors divided
   by twice the requests gives the same share), and the lag rule uses `max`.
5. **5xx axis showed 10000%.** When all values are 0, Grafana uses a 0–100 axis, and 100 shown as
   a percent is 10000%. The first try put `softMax` in the wrong place. For time-series panels it is
   `custom.axisSoftMax`.
6. **Grafana did not reload the edited JSON** by itself (bind mount on Windows). We restarted the
   container.

## How we checked it works

- `./mvnw -pl backend/platform-starter test`: first failed to compile (RED), then passed (GREEN).
- `./mvnw clean verify`: BUILD SUCCESS, all 7 modules, no test failures.
- `promtool check rules /etc/prometheus/alerts.yml` in the `prom/prometheus:v3.17.0` container:
  "SUCCESS: 2 rules found", exit 0. `promtool check config` also passed.
- Stack: `--profile apps --profile observability` with `APPS_SPRING_PROFILES=dev`.
  `MODE=compose bash infra/smoke.sh` passed 4 times.
- Traffic: 5 × `ping?emit=true` (Kafka events), then a 300-request parallel burst, which gave 28 × 429.
- `GET localhost:9090/api/v1/targets`: the 4 `apps-container` targets were `up`.
- `GET localhost:9090/api/v1/rules`: both rules had health `ok`.
- Each panel query run against Prometheus: all 8 returned series. We opened the dashboard in a
  browser and every panel drew lines.

## Words to know

| Word | Meaning in simple words |
|---|---|
| Metric | A number measured again and again over time, e.g. requests per second. |
| Scrape | Prometheus calling an app's metrics URL to read its numbers. |
| Gauge | A metric that can go up and down (heap used, lag age). |
| Counter | A metric that only goes up (total requests). `rate()` turns it into "per second". |
| Histogram buckets | Counts of requests faster than each time limit. Used to work out percentiles. |
| p95 | 95% of requests were faster than this time. |
| PromQL | Prometheus's query language (`rate`, `sum by`, `histogram_quantile`). |
| Job / target | A target is one URL Prometheus scrapes. A job is a named group of targets. |
| Alert rule | A PromQL condition. When it is true for the `for:` time, the alert fires. |
| Consumer lag | How far a Kafka consumer is behind the newest messages. |
| RecordInterceptor | A Spring Kafka hook that sees every record before the listener runs. |
| Provisioning | Grafana loading datasources and dashboards from files at startup. |

## Test yourself

1. Why does the lag alert need "unread messages > 0" as well as "age > 30 s"?
2. The apps already had `exposure.include: health, info`. Why did adding `prometheus` to the
   starter's defaults not work until we removed those lines?
3. Why do the HTTP queries leave out `uri=~"/actuator.*"`?
4. The gateway is counted twice in container mode. Why does this not break the 5xx alert?
5. Why does `ConsumerRecordAgeMeter` read the time from `registry.config().clock()`?

<details>
<summary>Answers</summary>

1. The age is "time since the last record". On a quiet topic no records come, so the age grows,
   but nothing is waiting. Real lag means records are waiting *and* the last one handled is old.
2. The starter's defaults have the lowest priority. An app's own `application.yml` wins, so
   `health, info` replaced the starter's list.
3. Prometheus scrapes and Docker health checks call actuator all the time. They would make the
   request rate look busy and hide the share of real errors.
4. The rule divides 5xx by all requests. Both are doubled, so the share stays the same.
5. So the test can use a `MockClock` and move time forward exactly. That makes the result
   predictable (exactly 45.0 s, not "about 45").

</details>

## Learn more

- [Spring Boot: Metrics](https://docs.spring.io/spring-boot/reference/actuator/metrics.html): the Prometheus endpoint, common tags, and histograms.
- [Micrometer: Prometheus](https://docs.micrometer.io/micrometer/reference/implementations/prometheus.html): how meter names become Prometheus names.
- [Spring for Apache Kafka: Message listener containers](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html): what `RecordInterceptor` is and when it runs.
- [Prometheus: Configuration](https://prometheus.io/docs/prometheus/latest/configuration/configuration/): `scrape_configs`, jobs and targets.
- [Prometheus: Alerting rules](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/): `expr`, `for`, labels and annotations.
- [Prometheus: Histograms and summaries](https://prometheus.io/docs/practices/histograms/): how `histogram_quantile` works out a p95.
- [Grafana: Provisioning](https://grafana.com/docs/grafana/latest/administration/provisioning/): loading dashboards and datasources from files.
