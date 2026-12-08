# Task 14: Gateway per-IP rate limiting - learning note

> Task: [task14.md](../../../tasks/platform/task14.md) · Commit: not committed yet · Date: 2026-12-06

## In one minute
The gateway (T13) now limits how many requests one client IP address can send. Each IP gets a
**token bucket** in Redis: 20 new tokens per second, at most 40, and each request costs 1 token.
When the bucket is empty, the gateway answers **429 Too Many Requests** as problem JSON with
`code: RATE_LIMITED` and a `Retry-After` header that says how many seconds to wait. The buckets live
in Redis, so two or more gateway instances share one budget per IP. A client cannot get a fresh
budget by sending a fake `X-Forwarded-For` header, because the gateway only believes that header
from proxies listed in its configuration. The project needs this before the registration rush:
one script or one bad client must not flood the platform.

## The big picture

```mermaid
flowchart LR
  A["Client<br/>sends a request"] --> B["RateLimitedProblemFilter<br/>wraps the response first"]
  B --> C["TrustedProxyIpKeyResolver<br/>key = client IP"]
  C --> D["RedisRateLimiter<br/>takes a token from the bucket in Redis"]
  D -->|token left| E["Route<br/>forwards to the app"]
  D -->|bucket empty| F["429 problem JSON<br/>RATE_LIMITED + Retry-After"]
```

## The files

### `backend/gateway/pom.xml`
- **What it does:** adds two dependencies.
- **Why it exists:** the rate limiter needs a Redis client, and the tests need a real Redis.
- **Key lines:**
  ```xml
  <artifactId>spring-boot-starter-data-redis-reactive</artifactId>   <!-- main code -->
  <artifactId>testcontainers</artifactId>                            <!-- tests only -->
  ```
  "Reactive" because the gateway runs on WebFlux: the Redis call must not block a thread.
  Spring Cloud Gateway's `RedisRateLimiter` uses this reactive client to run a small Lua script in
  Redis.

### `RateLimitConfig.java`
- **What it does:** reads `campus.gateway.rate-limit.*` from `application.yml` and creates two beans:
  the `RedisRateLimiter` and the `TrustedProxyIpKeyResolver`.
- **Why it exists:** the `RequestRateLimiter` filter needs a **rate limiter** (how many) and a
  **key resolver** (counted per what). When the app has exactly one bean of each, the filter uses
  them by default, so the YAML needs no arguments.
- **Key lines:**
  ```java
  @ConfigurationProperties("campus.gateway.rate-limit")
  record RateLimitProperties(int replenishRate, int burstCapacity, int requestedTokens, List<String> trustedProxies) {}

  @Bean
  RedisRateLimiter redisRateLimiter(RateLimitProperties limit) {
      return new RedisRateLimiter(limit.replenishRate(), limit.burstCapacity(), limit.requestedTokens());
  }
  ```
  `@ConfigurationProperties` binds YAML keys to the record: `replenish-rate` → `replenishRate`.
  Our own `RedisRateLimiter` bean replaces the one Spring Cloud Gateway would create, because
  that one is created only when no other exists (`@ConditionalOnMissingBean`).
- **Like in plain Java:** a small factory that reads a settings file and builds two objects.

### `TrustedProxyIpKeyResolver.java`
- **What it does:** decides the **key** of each request, which is the client's IP address.
- **Why it exists:** the default key resolver in Spring Cloud Gateway uses the logged-in user, and
  we have no login yet. The task also asks that a client cannot fake its IP.
- **Key lines:**
  ```java
  String peerIp = peer.getAddress().getHostAddress();
  if (!isTrusted(peerIp)) {
      return peerIp;               // not from our proxy: ignore X-Forwarded-For
  }
  return clientFromForwardedFor(request.getHeaders().getValuesAsList(FORWARDED_FOR), peerIp);
  ```
  - The **peer** is the machine that opened the TCP connection to the gateway. Nobody can fake it.
  - `X-Forwarded-For` is a header that proxies add: `client, proxy1, proxy2`. Any client can also
    write it, so it is believed only when the peer is in `trusted-proxies`.
  - `clientFromForwardedFor` walks the list **from the right** and returns the first address that
    is not a trusted proxy. Each proxy appends what it saw on the right. So the rightmost
    untrusted address was written by our own proxy, and anything to its left may be the client's
    lie.
  - `IpRange` checks CIDR ranges like `10.0.0.0/8`: the first 8 bits must match. It compares bit
    by bit and works for IPv4 (4 bytes) and IPv6 (16 bytes).
  - `NetUtil.createByteArrayFromIpAddressString` (from Netty) turns `"10.1.2.3"` into bytes and
    returns `null` for anything that is not an IP literal. Unlike `InetAddress.getByName`, it never
    does a DNS lookup, so a header value like `evil.example.org` cannot make the gateway call DNS.
  - A bad range in the config fails at startup with a message that shows the value and an example:
    `Trusted proxy range 'proxy.example.org/8' is not an IP address or CIDR range like 10.0.0.0/8 or ::1/128`.

### `RateLimitedProblemFilter.java`
- **What it does:** makes the gateway's 429 a problem JSON answer with a `Retry-After` header.
- **Why it exists:** Spring Cloud Gateway's `RequestRateLimiter` answers 429 with an **empty**
  body. That breaks the spec rule "problem JSON for every error", and the client would not know
  when to retry.
- **Key lines:**
  ```java
  return chain.filter(exchange.mutate().response(new RateLimitedResponse(exchange.getResponse())).build());
  ...
  @Override
  public Mono<Void> setComplete() {
      if (!HttpStatus.TOO_MANY_REQUESTS.equals(getStatusCode())) {
          return super.setComplete();
      }
      ...
      return problems.write(getDelegate(), HttpStatus.TOO_MANY_REQUESTS, detail, ProblemJsonWriter.newTraceId());
  }
  ```
  - This is a **global filter** with the highest priority, so it runs before every other filter.
    It swaps the response for a **decorator**: an object that passes every call on to the real
    response, except the calls it overrides.
  - The rate limiter ends an empty answer by calling `setComplete()`. The decorator catches that
    call and, when the status is 429, writes the problem body instead.
  - When an app itself answers 429, the gateway forwards it with a body (`writeWith`, not
    `setComplete`), so the app's own answer stays unchanged.
  - `retryAfterSeconds` = round up (tokens per request ÷ tokens per second), at least 1. It reads
    both numbers from the limiter's own `X-RateLimit-*` headers, so a route with a different limit
    would get the right value too. With the defaults (1 ÷ 20) it is 1 second.

### `ProblemJsonWriter.java` and `GatewayProblemHandler.java`
- **What they do:** `ProblemJsonWriter` writes a `ProblemBody` as `application/problem+json`, with a
  trace id. `GatewayProblemHandler` (from T13) now calls it instead of having its own copy.
- **Why it exists:** the 429 filter and the T13 error handler need the same "write problem JSON"
  code. Moving it into one class means the shape is defined once. The behavior of the T13 handler
  did not change, and its 10 tests still pass.
- **Key lines:**
  ```java
  Mono<Void> write(ServerHttpResponse response, HttpStatusCode status, String detail, String traceId)
  ```
  For 429 the shared `ProblemCode.RATE_LIMITED` exists, so the body gets
  `type: https://campus.edu/problems/rate-limited`, `title: Rate limited`, `code: RATE_LIMITED`.

### `backend/gateway/src/main/resources/application.yml`
- **What it does:** turns the limiter on for every route and holds its numbers.
- **Key lines:**
  ```yaml
  default-filters:
    - RequestRateLimiter
  ...
  campus:
    gateway:
      rate-limit:
        replenish-rate: 20
        burst-capacity: 40
        requested-tokens: 1
        trusted-proxies: []
  ```
  - `default-filters` run on **every** route, so `/ws/**` WebSocket handshakes also count.
  - `trusted-proxies: []` means "trust nobody": the key is always the direct peer. T15/T18 can add
    the range of a real proxy (for example a load balancer) here.
  - A long comment in the file explains how a route adds a second limit later (registration's
    per-user limit): give it its own key resolver **and** its own limiter bean. Do not give a
    route `redis-rate-limiter.*` arguments: the limiter stores those per route, so they would also
    replace the per-IP numbers on that route.

### `RateLimitIT.java`
- **What it does:** starts the real gateway against a real Redis and checks the 4 cases of the task.
- **Key lines:**
  ```java
  settings.put("campus.gateway.rate-limit.replenish-rate", "1");
  settings.put("campus.gateway.rate-limit.burst-capacity", "60");
  settings.put("campus.gateway.rate-limit.requested-tokens", "20");
  ```
  A test budget with no timing races: each request costs 20 tokens and the bucket holds 60, so
  exactly 3 requests pass. The next 20 tokens take 20 seconds to come back, much longer than the
  test. (`Retry-After` is therefore `20` in this test.)
  - Every test request comes from `127.0.0.1`. The main test gateway trusts loopback as a proxy,
    so each test picks the "client IP" with `X-Forwarded-For`.
  - **Burst:** 3 × 200, then 429 with the full problem shape and `Retry-After: 20`.
  - **Other IP:** after IP A is limited, IP B still gets 200.
  - **Spoofing:** a second gateway that trusts nobody. 4 requests, each with a different fake
    `X-Forwarded-For` → the 4th is still 429, because all were counted as `127.0.0.1`.
  - **Shared budget:** a third gateway on another port, same Redis. Requests alternate between the
    two gateways; the 4th is 429. Only a shared bucket in Redis can explain that.
  - `@BeforeEach` runs `redis-cli FLUSHALL`, so every test starts with full buckets.

### `RedisTestContainer.java` and the change in `GatewayRoutingIT.java`
- **What it does:** one Redis container (the same image as Compose, `redis:8.8.4-alpine3.23`)
  for all gateway ITs, plus `register(...)`, which gives Spring its host and port.
- **Why it exists:** every `/api/v1` request now asks Redis for a token, so `GatewayRoutingIT`
  (T13) needs a Redis too. One line was added there: `RedisTestContainer.register(registry);`.

### `TrustedProxyIpKeyResolverTest.java` and `RateLimitedProblemFilterTest.java`
- **What they do:** fast unit tests, no Docker. 9 tests for the key resolver (untrusted peer, trusted
  peer, proxy chain, no header, IPv6, bad config) and 4 tests for the `Retry-After` math (default,
  rounding up, missing headers, garbage headers).

### `SPEC-platform.md`, `tasks/todo.md`, `tasks/plan.md`, `tasks/platform/task14.md`
- **What they do:** R1 is ticked with notes on how it works (per IP **per route**, WebSocket
  handshakes count, fail open). T14 is ticked in the task list, the plan and the task file.

## Decisions and why
- **Use Spring Cloud Gateway's own `RequestRateLimiter` + `RedisRateLimiter`.** The task names it.
  The Lua script runs atomically in Redis, so two gateways can never both take the last token.
- **Default filter on every route.** The task says "default filter". Side effect: `/ws/**`
  handshakes count too, which is harmless: one request per WebSocket connection.
- **Budget per IP per route.** `RedisRateLimiter` builds its Redis key from the route id and the
  client key. So one IP has 20/s on core-app routes and another 20/s on registration routes. We
  kept the library's behavior and wrote it in the spec.
- **Trust nobody by default.** A wrong trust list lets clients fake their IP. An empty list is
  safe; the only cost is that, behind a proxy, all clients would share the proxy's bucket until
  its range is configured.
- **Fail open.** If Redis is down, `RedisRateLimiter` allows the request (library behavior). A
  broken Redis should not take the whole platform offline.
- **Decorator, not `throw-on-limit`.** The library can also throw an exception on limit. We kept
  the task's design (a separate filter), which leaves the T13 error handler unchanged.
- **Extract `ProblemJsonWriter`.** Two classes needed the same code, so it now lives in one place.

## Problems we hit
- **The extra test gateways ignored their settings.** `SpringApplicationBuilder.properties(...)`
  sets **default** properties, the lowest priority, so `application.yml` (20/40, trust nobody) won.
  Two tests got 200 where they expected 429. We found it by running the real gateway with the test
  numbers: there the 4th request was 429 with `Retry-After: 20`, so the gateway was fine and the
  test setup was wrong. Fix: pass the settings as command-line arguments (`--key=value`), which
  have high priority.
- **A 504 in a later test.** The first version closed each extra gateway at the end of its test.
  Closing a gateway disposes Reactor Netty's **shared** event loops (the threads that do the
  network work), and the main test gateway still used them, so its next request timed out. Fix:
  each extra gateway is started once and stops when the test JVM ends, like the Redis container.
- **T13's warning was wrong.** After T13 the report said `-DskipUTs` breaks the shared-kernel
  coverage gate. A clean run (`clean verify -DskipUTs`) shows "Skipping JaCoCo execution due to
  missing execution data file" and passes. The T13 failure most likely came from coverage data
  left over from an earlier partial build.

## How we checked it works
- RED: the new tests did not compile (the classes did not exist). Later, 3 of 4 `RateLimitIT` tests
  failed for the test-setup reasons above, which showed the tests can fail.
- `./mvnw -pl backend/gateway verify` → `GatewayRoutingIT` 10/10, `RateLimitIT` 4/4,
  `TrustedProxyIpKeyResolverTest` 9/9, `RateLimitedProblemFilterTest` 4/4,
  `GatewayProblemHandlerTest` 4/4.
- `./mvnw verify` (whole repo) → `BUILD SUCCESS`, all 7 modules.
- `./mvnw -pl backend/gateway -am clean verify -DskipUTs` (the task's Verify step) → `BUILD SUCCESS`.
- By hand: the gateway with `spring-boot:run` against the Compose Redis, budget 1/60/20. Five
  `curl` calls: `X-RateLimit-Remaining` went 40 → 20 → 0, then `429` with `Retry-After: 20`.

## Words to know
| Word | Meaning in simple words |
|---|---|
| Rate limiting | Allowing only a certain number of requests per time, per client. |
| Token bucket | A counter that fills up at a steady speed to a maximum; each request takes tokens out. Empty = wait. |
| Replenish rate | How many tokens are added each second. |
| Burst capacity | The most tokens the bucket can hold, i.e. the biggest burst allowed at once. |
| Key resolver | Code that decides "whose bucket" a request uses (here: the client IP). |
| `X-Forwarded-For` | A header proxies add with the address they received the request from. Clients can fake it. |
| Trusted proxy | A machine in front of the gateway (e.g. a load balancer) whose `X-Forwarded-For` we believe. |
| CIDR | A way to write an IP range: `10.0.0.0/8` = every address whose first 8 bits match. |
| 429 Too Many Requests | "You sent too many requests; slow down." |
| `Retry-After` | Response header: how many seconds the client should wait before trying again. |
| Decorator | An object that wraps another, passes calls through, and changes only some of them. |
| Fail open | When the safety system breaks, let traffic through instead of blocking everything. |
| Lua script | A small program that Redis runs in one step, so no other command can run in between. |

## Test yourself
1. Why is `X-Forwarded-For` ignored when the request does not come from a trusted proxy?
2. Why does the resolver read the proxy chain from the right, not from the left?
3. Why can two gateway instances share one budget, and what would break if each kept its
   buckets in memory?
4. Why does the test use "20 tokens per request, bucket of 60, 1 token per second" instead of the
   real 20/40/1?
5. Why does `RateLimitedProblemFilter` not change a 429 that an app sends?

<details>
<summary>Answers</summary>

1. Any client can write that header. If the gateway believed it from anyone, a client could send a
   new fake IP with each request and get a fresh bucket every time.
2. Each proxy appends on the right. The rightmost untrusted address was added by our own proxy and
   is the real client. Everything further left came from the client and may be invented.
3. The buckets live in Redis, and every instance reads and updates the same keys there (in one
   atomic Lua script). With in-memory buckets, N instances would allow N times the limit.
4. With the real numbers, tokens refill every 50 ms, so a slow test machine could get a new token
   between requests and the result would change from run to run. With the test numbers, exactly 3
   requests pass and the next token needs 20 seconds: the result is always the same.
5. The app's 429 is forwarded with a body (`writeWith`). The filter only acts on `setComplete()`,
   which is the empty answer the gateway's own limiter sends.
</details>

## Learn more
- [Spring Cloud Gateway: RequestRateLimiter filter](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/gatewayfilter-factories/requestratelimiter-factory.html) - key resolvers, `RedisRateLimiter`, replenish rate, burst capacity, requested tokens.
- [Spring Cloud Gateway: default filters](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/gatewayfilter-factories/default-filters.html) - filters that run on every route.
- [Spring Cloud Gateway: global filters](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/global-filters.html) - `GlobalFilter` and filter order.
- [MDN: X-Forwarded-For](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/X-Forwarded-For) - the header format and why parsing it is a security matter.
- [MDN: Retry-After](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Retry-After) - the header the 429 answer carries.
- [Spring Boot: externalized configuration order](https://docs.spring.io/spring-boot/reference/features/external-config.html) - why default properties lose to `application.yml` and command-line arguments win.
- [Testcontainers for Java: GenericContainer](https://java.testcontainers.org/features/creating_container/) - starting any Docker image for a test.
