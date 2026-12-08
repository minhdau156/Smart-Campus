package edu.campus.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-IP rate limiting against a real Redis (spec R1). Every request comes from 127.0.0.1, so the
 * test gateway trusts loopback as a proxy and each test picks the client IP with X-Forwarded-For.
 *
 * <p>Budget in this test: each request costs 20 tokens, the bucket holds 60 and refills 1 token per
 * second. So exactly 3 requests pass, and the next token arrives only after 20 s: no timing races.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RateLimitIT {

    private static final int REQUESTS_ALLOWED = 3;
    private static final HttpServer CORE_APP = stubCoreApp();

    private static ConfigurableApplicationContext secondTrustingGateway;
    private static ConfigurableApplicationContext untrustingGateway;

    @DynamicPropertySource
    static void gatewaySettings(DynamicPropertyRegistry registry) {
        RedisTestContainer.register(registry);
        testBudget(trusting()).forEach((key, value) -> registry.add(key, () -> value));
    }

    @AfterAll
    static void stopStub() {
        CORE_APP.stop(0);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void emptyAllBuckets() throws Exception {
        RedisTestContainer.flushAll();
    }

    @Test
    void burst_overTheLimit_returns429ProblemJsonWithRetryAfter() throws Exception {
        sendAllowedRequests(port, "203.0.113.1");

        HttpResponse<String> limited = get(port, "203.0.113.1");

        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(limited.headers().firstValue("Retry-After")).hasValue("20");
        JsonNode body = json.readTree(limited.body());
        assertThat(body.get("type").asString()).isEqualTo("https://campus.edu/problems/rate-limited");
        assertThat(body.get("title").asString()).isEqualTo("Rate limited");
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("detail").asString()).contains("20");
        assertThat(body.get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(body.get("traceId").asString()).matches("[0-9a-f]{32}");
    }

    @Test
    void otherIp_whileFirstIpIsLimited_isNotAffected() throws Exception {
        sendAllowedRequests(port, "203.0.113.1");
        assertThat(get(port, "203.0.113.1").statusCode()).isEqualTo(429);

        HttpResponse<String> otherIp = get(port, "203.0.113.2");

        assertThat(otherIp.statusCode()).isEqualTo(200);
    }

    @Test
    void spoofedForwardedFor_fromUntrustedSource_isIgnored() throws Exception {
        int untrustingPort = portOf(untrustingGateway());
        for (int i = 0; i < REQUESTS_ALLOWED; i++) {
            assertThat(get(untrustingPort, "198.51.100." + i).statusCode()).isEqualTo(200);
        }

        HttpResponse<String> newSpoofedIp = get(untrustingPort, "198.51.100.99");

        assertThat(newSpoofedIp.statusCode()).isEqualTo(429);
    }

    @Test
    void twoGatewayInstances_sameIp_shareOneBudget() throws Exception {
        int secondPort = portOf(secondTrustingGateway());
        assertThat(get(port, "203.0.113.7").statusCode()).isEqualTo(200);
        assertThat(get(secondPort, "203.0.113.7").statusCode()).isEqualTo(200);
        assertThat(get(port, "203.0.113.7").statusCode()).isEqualTo(200);

        HttpResponse<String> fourthOnSecondInstance = get(secondPort, "203.0.113.7");

        assertThat(fourthOnSecondInstance.statusCode()).isEqualTo(429);
    }

    private void sendAllowedRequests(int gatewayPort, String clientIp) throws Exception {
        for (int i = 0; i < REQUESTS_ALLOWED; i++) {
            assertThat(get(gatewayPort, clientIp).statusCode()).isEqualTo(200);
        }
    }

    private HttpResponse<String> get(int gatewayPort, String clientIp) throws IOException, InterruptedException {
        // 127.0.0.1, not "localhost": the peer address must be the trusted IPv4 loopback.
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + gatewayPort + "/api/v1/platform/ping"))
                .header("X-Forwarded-For", clientIp)
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, String> trusting() {
        return Map.of("campus.gateway.rate-limit.trusted-proxies", "127.0.0.1/32,::1/128");
    }

    private static Map<String, String> testBudget(Map<String, String> trust) {
        Map<String, String> settings = new HashMap<>(trust);
        settings.put("campus.gateway.rate-limit.replenish-rate", "1");
        settings.put("campus.gateway.rate-limit.burst-capacity", "60");
        settings.put("campus.gateway.rate-limit.requested-tokens", "20");
        settings.put("CORE_APP_URI", "http://localhost:" + CORE_APP.getAddress().getPort());
        return settings;
    }

    private static synchronized ConfigurableApplicationContext secondTrustingGateway() {
        if (secondTrustingGateway == null) {
            secondTrustingGateway = startGateway(testBudget(trusting()));
        }
        return secondTrustingGateway;
    }

    private static synchronized ConfigurableApplicationContext untrustingGateway() {
        if (untrustingGateway == null) {
            untrustingGateway = startGateway(testBudget(Map.of()));
        }
        return untrustingGateway;
    }

    // Never closed before the test JVM ends: closing a gateway disposes Reactor Netty's shared
    // event loops, which every other gateway in this JVM still uses.
    private static ConfigurableApplicationContext startGateway(Map<String, String> settings) {
        Map<String, String> properties = new HashMap<>(settings);
        properties.put("server.port", "0");
        properties.put("spring.data.redis.host", RedisTestContainer.started().getHost());
        properties.put(
                "spring.data.redis.port",
                String.valueOf(RedisTestContainer.started().getMappedPort(6379)));
        // Command-line arguments, not builder.properties(): those are defaults that application.yml overrides.
        String[] args = properties.entrySet().stream()
                .map(setting -> "--" + setting.getKey() + "=" + setting.getValue())
                .toArray(String[]::new);
        return new SpringApplicationBuilder(GatewayApplication.class).run(args);
    }

    private static int portOf(ConfigurableApplicationContext gateway) {
        return Integer.parseInt(gateway.getEnvironment().getRequiredProperty("local.server.port"));
    }

    private static HttpServer stubCoreApp() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            byte[] body = "{\"app\":\"core-app\"}".getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the core-app stub on a free port", e);
        }
    }
}
