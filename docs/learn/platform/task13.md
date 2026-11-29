# Task 13: Gateway routes + smoke script - learning note

> Task: [task13.md](../../../tasks/platform/task13.md) · Commit: `9673f44` · Date: 2026-11-29

## In one minute
Until now each app had its own port (8081, 8082, 8083), and a client had to know which port owns
which URL. This task adds the **gateway**: one app on port **8080** that every client calls. It
looks at the path and **forwards** the request to the right app. When it cannot (no app owns the
path, the app is down, the app is too slow) it answers with **problem JSON** (404, 503, 504), the
same error shape the other apps use, never an HTML error page. A small script,
`infra/smoke.sh`, checks in a few seconds that all 4 apps are up and reachable through the gateway.
The project needs this now because the web app (T19) and rate limiting (T14) both sit on top of
the gateway.

## The big picture

```
 client ──► gateway :8080
              │  path /api/v1/registration/**   ──► registration-service :8082
              │  path /api/v1/notification/**   ──► notification-service :8083
              │  path /ws/**  (WebSocket)       ──► notification-service :8083
              │  any other /api/v1/**           ──► core-app :8081
              │
              └─ gateway's own errors (GatewayProblemHandler):
                   no route            → 404 NOT_FOUND
                   app down            → 503 SERVICE_UNAVAILABLE
                   app too slow        → 504 GATEWAY_TIMEOUT
```

An error that an app answers itself (for example core-app's own 404 or 409) is not an error for
the gateway. It passes through unchanged, and it is already problem JSON.

## The files

### `pom.xml` (root)
- **What it does:** lists `backend/gateway` as a new module.
- **Why it exists:** Maven only builds modules that are listed. Without this line,
  `./mvnw verify` would skip the gateway and its tests.
- **Key lines:**
  ```xml
  <module>backend/gateway</module>
  ```

### `backend/gateway/pom.xml`
- **What it does:** the gateway's dependencies.
- **Why it exists:** the gateway needs Spring Cloud Gateway, the health endpoint, and our shared
  error types.
- **Key lines:**
  ```xml
  <artifactId>spring-cloud-starter-gateway-server-webflux</artifactId>
  <artifactId>spring-boot-starter-actuator</artifactId>
  <artifactId>platform-starter</artifactId>
  ```
  - `spring-cloud-starter-gateway-server-webflux`: the gateway itself. "webflux" means it is
    **reactive**: it runs on Netty and does not keep one thread waiting per request. This is the
    flavor the spec asks for. No version is written: it comes from the Spring Cloud BOM in the
    root pom (Spring Cloud 2025.1.5 → Gateway 5.0.5).
  - `spring-boot-starter-actuator`: gives `/actuator/health`, which `smoke.sh` checks.
  - `platform-starter`: gives `ProblemBody` (the error JSON shape) and `ProblemCode`. Its Spring
    MVC parts stay **off** here, because they are marked `@ConditionalOnWebApplication(type =
    SERVLET)` and the gateway is not a servlet (MVC) app.
- **Like in plain Java:** a dependency list, like `package.json` "dependencies" in npm.

### `GatewayApplication.java`
- **What it does:** the `main` method that starts the gateway.
- **Why it exists:** every Spring Boot app needs one class with `@SpringBootApplication`.
  The gateway has no controllers: all its "endpoints" are the routes in `application.yml`.

### `backend/gateway/src/main/resources/application.yml`
- **What it does:** the routes, the time limits and the port.
- **Why it exists:** routes as settings (not code) are easy to read and easy to change.
- **Key lines:**
  ```yaml
  spring.cloud.gateway.server.webflux:
    routes:
      - id: registration
        uri: ${REGISTRATION_URI:http://localhost:8082}
        predicates:
          - Path=/api/v1/registration/**
        order: 1
      ...
      - id: core
        uri: ${CORE_APP_URI:http://localhost:8081}
        predicates:
          - Path=/api/v1/**
        order: 100
    httpclient:
      connect-timeout: 3000   # ms
      response-timeout: 30s
  ```
  - A **route** = an `id`, a target `uri`, and **predicates** (conditions). `Path=/api/v1/**`
    matches every path that starts with `/api/v1/`.
  - `${REGISTRATION_URI:http://localhost:8082}`: use the setting `REGISTRATION_URI` if it exists
    (for example an environment variable in a container), else the default after `:`. So T15's
    containers can point the gateway at `http://registration-service:8082` without changing code.
  - `order`: lower is checked first. `/api/v1/**` also matches `/api/v1/registration/ping`, so the
    catch-all `core` route must be checked **last** (order 100).
  - The `/ws/**` route uses an `http://` URI too. When a request has the header
    `Upgrade: websocket`, the gateway's WebSocket filter opens a `ws://` connection to the same
    address by itself.
  - `connect-timeout` / `response-timeout`: how long the gateway waits to connect and to get an
    answer. After that, it gives up and the problem handler turns it into 503 or 504.
  - The prefix is `spring.cloud.gateway.server.webflux.*`. Older guides on the web show
    `spring.cloud.gateway.routes`; that is the old name. We checked the new names in the Gateway
    5.0.5 jar's `spring-configuration-metadata.json`.

### `GatewayProblemHandler.java`
- **What it does:** turns every error the gateway hits into a `ProblemBody` written as
  `application/problem+json`.
- **Why it exists:** without it, Spring Boot's default handler answers a browser with an **HTML**
  error page, and answers "app down" with **500** (a server bug) instead of 503 (try again later).
  Both break the spec rule "problem JSON for every error".
- **Key lines:**
  ```java
  @Component
  @Order(-2)
  class GatewayProblemHandler implements ErrorWebExceptionHandler {
  ```
  `ErrorWebExceptionHandler` is WebFlux's "last chance" error hook. Spring Boot's own one has order
  `-1`. Ours has `-2`, so it runs **first** and Boot's never sees the error.
  ```java
  static HttpStatusCode statusFor(Throwable error) {
      if (error instanceof ResponseStatusException withStatus) {
          return withStatus.getStatusCode();          // no route (404), response timeout (504)
      }
      for (Throwable cause = error; cause != null; cause = cause.getCause()) {
          if (cause instanceof ConnectException) return HttpStatus.SERVICE_UNAVAILABLE;  // 503
          if (cause instanceof TimeoutException) return HttpStatus.GATEWAY_TIMEOUT;      // 504
      }
      return HttpStatus.INTERNAL_SERVER_ERROR;        // 500
  }
  ```
  Netty often **wraps** the real error inside another exception, so the loop walks down the
  `getCause()` chain. Netty's `ConnectTimeoutException` is a subclass of `ConnectException`, so
  "could not connect in 3 s" is also a 503.
  ```java
  if (response.isCommitted()) return Mono.error(error);
  ```
  If part of the answer is already sent, the status can no longer change, so we give up.
  ```java
  response.writeWith(Mono.just(buffer));
  ```
  In WebFlux you do not "return" a body: you give the response a stream (`Mono`) of bytes to send.
  The bytes come from Jackson's `JsonMapper` (Jackson 3, from Spring Boot 4).
  - For 503 and 504 there is no `ProblemCode` (the shared enum has exactly 5 codes, and a test
    keeps it that way). So the code comes from the HTTP status name, e.g. `SERVICE_UNAVAILABLE`,
    with type `https://campus.edu/problems/service-unavailable`. This is the same rule that
    `CampusProblemHandler` (platform-starter) already uses for statuses without a ProblemCode.
  - The cause (which address failed) goes to the **log** only; the client gets a short message and
    a `traceId`. The trace id is a random 32-hex string for now; T16 replaces it with the real
    OpenTelemetry id.
- **Like in plain Java:** a big `try { ... } catch (Exception e) { write a nice error }` around
  every request.

### `GatewayRoutingIT.java`
- **What it does:** starts the real gateway on a random port with **three stub backends**, and
  checks each route plus the 404, 503 and 504 cases (10 tests).
- **Why it exists:** routing is all configuration, so only a real request proves it works.
- **Key lines:**
  ```java
  HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
  ```
  A **stub** = a fake app that gives a fixed answer. We use the JDK's built-in
  `com.sun.net.httpserver.HttpServer`, so no extra test library is needed. Each stub answers
  `{"app":"<name>","path":"<path it got>"}`, so a test can see where the request went.
  ```java
  @DynamicPropertySource
  static void backends(DynamicPropertyRegistry registry) {
      registry.add("REGISTRATION_URI", () -> uriOf(REGISTRATION));
  ```
  Puts the stubs' addresses into the same settings the containers use. This also proves that the
  URIs can be changed from outside.
  - **504:** the test sets `response-timeout=1s`, and the stub's `/api/v1/slow` waits 3 s.
  - **503:** a `@Nested` class adds one more `@DynamicPropertySource` that points
    `REGISTRATION_URI` at a free port where nothing listens. Spring starts a second gateway for
    it. A second test there shows the other apps still answer.
  - **Browser case:** a request with `Accept: text/html` must still get problem JSON.
  - The WebSocket route is checked with a plain GET to `/ws/info`. That proves where the route
    points; a real WebSocket test waits until something serves `/ws` (notification module).

### `GatewayProblemHandlerTest.java`
- **What it does:** 4 fast unit tests of `statusFor`: a status is kept, a wrapped
  `ConnectException` is 503, a `TimeoutException` is 504, anything else is 500.
- **Why it exists:** the "wrapped cause" and "500" paths are hard to cause through real HTTP.

### `infra/smoke.sh`
- **What it does:** in a few seconds, checks that the system is up. Exits `1` if any check fails.
- **Why it exists:** after starting 4 apps you want one command that says "all good" or tells
  you exactly what is broken. It is also used before closing the module (spec Testing Strategy).
- **Key lines:**
  ```bash
  BASE_URL="${BASE_URL:-http://localhost:8080}"
  MODE="${MODE:-local}"
  check_ping /api/v1/platform/ping core-app
  ```
  - `${BASE_URL:-...}`: use the variable if set, else the default. So the script also works
    against another host.
  - `check_ping` calls the ping through the gateway with `curl -fsS` (`-f` = fail on HTTP
    errors like 503) and checks that the JSON says `"app":"core-app"`. That proves the request
    reached the **right** app, not just *an* app.
  - Health: in `MODE=local` it calls `/actuator/health` on each app's own port and looks for
    `"status":"UP"`. In `MODE=compose` it asks `docker compose ps --format '{{.Health}}'` for each
    app container (the `apps` profile arrives in T15, so this mode is not tried yet).
  - It does **not** stop at the first failure (`set -e` is not used): it runs every check, prints
    `ok` or `FAIL` for each, and exits 1 at the end if `failures > 0`.
  - The file is stored in git as executable (`git update-index --chmod=+x`), like `replay.sh`.

### `SPEC-platform.md`, `tasks/todo.md`, `tasks/plan.md`, `tasks/platform/task13.md`
- **What they do:** I3 is ticked in the spec (with a note on how it was proven), and T13 is ticked
  in the task list, the plan and the task file.

## Decisions and why
- **JDK `HttpServer` as stub, not MockWebServer.** The task suggested MockWebServer (OkHttp). The
  JDK server needs no new dependency and is enough for "answer with this JSON" and "wait 3 s".
- **No new `ProblemCode` for 503/504.** `ProblemCodeTest` pins exactly 5 base codes on purpose.
  Instead, the gateway uses the same fallback as `CampusProblemHandler` (code from the status
  name). Clients still get a stable `code`.
- **Explicit `order` on routes.** Without it, route order depends on the list order in YAML. An
  explicit number makes "catch-all last" impossible to break by moving lines.
- **The gateway depends on platform-starter**, so it shares `ProblemBody` with the apps (one error
  shape everywhere) while its MVC-only beans stay off.
- **Connect timeout 3 s.** A down app fails fast (503) instead of hanging the client for Netty's
  default 45 s.

## Problems we hit
- **`-DskipUTs` broke the build.** Running `./mvnw -pl backend/gateway -am verify -DskipUTs`
  failed in shared-kernel: its JaCoCo coverage gate (≥ 90%) had no unit-test data. Fix: install
  the upstream modules once (`./mvnw -pl backend/platform-starter -am install -DskipTests
  -Djacoco.skip=true`), then run the gateway module alone.
- **Boot's default answers were wrong**, as expected in the RED step: after adding the routes, 4
  tests still failed: `application/json` or `text/html` instead of `application/problem+json`,
  and **500** instead of 503 for a down app. `GatewayProblemHandler` fixed all 4.

## How we checked it works
- RED: `GatewayRoutingIT` with no routes and no handler → 10 of 10 failed.
- After the routes: 6 passed, 4 failed (the error cases). After the handler: 10 of 10 passed.
- `./mvnw verify` (whole repo, with Testcontainers ITs and spotless) → `BUILD SUCCESS`, all 7
  modules.
- Manual (step 13.6): Compose infra up, then the 4 apps with `spring-boot:run`:
  - `bash infra/smoke.sh` → 3 pings `ok`, 4 health `UP`, `exit=0`;
  - `curl -i localhost:8080/nope` → `404`, `Content-Type: application/problem+json`;
  - registration-service stopped → `smoke.sh` printed 2 `FAIL` lines and `exit=1`, and
    `curl -i localhost:8080/api/v1/registration/ping` → `503` problem JSON with
    `code: SERVICE_UNAVAILABLE`.

## Words to know
| Word | Meaning in simple words |
|---|---|
| Gateway | One app in front of the others. Clients call only it; it forwards each request. |
| Route | A rule: "requests whose path looks like X go to address Y". |
| Predicate | The "looks like X" part of a route, e.g. `Path=/api/v1/**`. |
| Reactive / WebFlux | A style where a few threads serve many requests; work is described as streams (`Mono`, `Flux`) instead of waiting. |
| Netty | The network library under WebFlux and the gateway. |
| `Mono` | A stream with zero or one value (Project Reactor). |
| 503 Service Unavailable | "The server behind me is not there right now. Try again later." |
| 504 Gateway Timeout | "The server behind me did not answer in time." |
| Stub | A fake app with fixed answers, used in tests. |
| Smoke test | A quick check that the main things work at all, before deeper tests. |
| Exit code | The number a script returns: 0 = success, anything else = failure. |

## Test yourself
1. Why does the `core` route need `order: 100` and not `order: 1`?
2. Why is "app down" a 503 and not a 500?
3. Why does `statusFor` loop over `getCause()` instead of checking only `error` itself?
4. Why do the tests put the stub addresses into `REGISTRATION_URI` etc. instead of editing
   `application.yml` for tests?
5. Why does `smoke.sh` check `"app":"core-app"` in the ping answer, not just HTTP 200?

<details>
<summary>Answers</summary>

1. `/api/v1/**` also matches `/api/v1/registration/...`. If the catch-all were checked first, it
   would send registration requests to core-app.
2. 500 means "a bug in this server". The gateway has no bug: another app is missing. 503 tells the
   client the problem is temporary and it may retry.
3. Netty wraps the real error (e.g. `ConnectException`) inside other exceptions. Only looking at the
   top one would miss it and give 500.
4. Those are the same settings containers will use. Using them in the test proves that the backend
   URIs really can be changed from outside, without a code change.
5. A 200 only proves *some* app answered. Checking the app name proves the route sent the request
   to the *right* app.
</details>

## Learn more
- [Spring Cloud Gateway (server WebFlux) reference](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux.html) - routes, predicates, HTTP client timeouts.
- [Spring Boot: WebFlux error handling](https://docs.spring.io/spring-boot/reference/web/reactive.html#web.reactive.webflux.error-handling) - what `ErrorWebExceptionHandler` is and the order of handlers.
- [RFC 9457: Problem Details for HTTP APIs](https://www.rfc-editor.org/rfc/rfc9457) - the problem JSON format (the newer version of RFC 7807).
- [JDK `HttpServer` API](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html) - the small built-in server used as stub.
- [Spring Framework: `@DynamicPropertySource`](https://docs.spring.io/spring-framework/reference/testing/testcontext-framework/ctx-management/dynamic-property-sources.html) - settings computed at test start.
