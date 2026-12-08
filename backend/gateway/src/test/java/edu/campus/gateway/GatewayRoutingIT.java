package edu.campus.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the real gateway on a random port, with three small stub backends in place of core-app,
 * registration-service and notification-service. Each stub answers
 * {@code {"app":"<name>","path":"<path it received>"}}, so a test can see WHERE a request went.
 *
 * <p>The stubs are the JDK's built-in {@link HttpServer}: no extra test library needed. Their
 * addresses go into the same settings the containers use ({@code CORE_APP_URI}, ...), which also
 * proves that the backend URIs can be changed from outside.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // Short, so the 504 test does not wait long. The slow stub path waits 3 s.
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s")
class GatewayRoutingIT {

    private static final HttpServer CORE = stub("core-app");
    private static final HttpServer REGISTRATION = stub("registration-service");
    private static final HttpServer NOTIFICATION = stub("notification-service");

    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        RedisTestContainer.register(registry);
        registry.add("CORE_APP_URI", () -> uriOf(CORE));
        registry.add("REGISTRATION_URI", () -> uriOf(REGISTRATION));
        registry.add("NOTIFICATION_URI", () -> uriOf(NOTIFICATION));
    }

    @AfterAll
    static void stopStubs() {
        CORE.stop(0);
        REGISTRATION.stop(0);
        NOTIFICATION.stop(0);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();

    // ----- routes -----

    @Test
    void platformPingGoesToCoreApp() throws Exception {
        HttpResponse<String> response = get("/api/v1/platform/ping");

        assertThat(response.statusCode()).isEqualTo(200);
        assertForwardedTo(response, "core-app", "/api/v1/platform/ping");
    }

    @Test
    void anyOtherApiPathGoesToCoreApp() throws Exception {
        HttpResponse<String> response = get("/api/v1/courses/CS101?term=fall");

        assertThat(response.statusCode()).isEqualTo(200);
        assertForwardedTo(response, "core-app", "/api/v1/courses/CS101");
    }

    @Test
    void registrationPathsGoToRegistrationService() throws Exception {
        HttpResponse<String> response = get("/api/v1/registration/ping");

        assertThat(response.statusCode()).isEqualTo(200);
        assertForwardedTo(response, "registration-service", "/api/v1/registration/ping");
    }

    @Test
    void notificationPathsGoToNotificationService() throws Exception {
        HttpResponse<String> response = get("/api/v1/notification/ping");

        assertThat(response.statusCode()).isEqualTo(200);
        assertForwardedTo(response, "notification-service", "/api/v1/notification/ping");
    }

    @Test
    void webSocketPathsGoToNotificationService() throws Exception {
        // A plain GET (no WebSocket upgrade) is enough to prove where the /ws/** route points.
        HttpResponse<String> response = get("/ws/info");

        assertThat(response.statusCode()).isEqualTo(200);
        assertForwardedTo(response, "notification-service", "/ws/info");
    }

    // ----- the gateway's own errors -----

    @Test
    void unknownPathIs404ProblemJson() throws Exception {
        HttpResponse<String> response = get("/no/such/path");

        assertProblem(response, 404, "NOT_FOUND", "https://campus.edu/problems/not-found");
    }

    @Test
    void pathOutsideApiV1Is404EvenForABrowser() throws Exception {
        // A browser asks for HTML first. It must still get problem JSON, never an HTML error page.
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v2/anything"))
                        .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertProblem(response, 404, "NOT_FOUND", "https://campus.edu/problems/not-found");
    }

    @Test
    void slowBackendIs504ProblemJson() throws Exception {
        HttpResponse<String> response = get("/api/v1/slow");

        assertProblem(response, 504, "GATEWAY_TIMEOUT", "https://campus.edu/problems/gateway-timeout");
    }

    /** Same gateway, but registration-service points at a port where nothing listens. */
    @Nested
    class WhenAnAppIsDown {

        @DynamicPropertySource
        static void registrationIsDown(DynamicPropertyRegistry registry) {
            registry.add("REGISTRATION_URI", () -> "http://localhost:" + freePort());
        }

        @Test
        void requestToTheDownAppIs503ProblemJson() throws Exception {
            HttpResponse<String> response = get("/api/v1/registration/ping");

            assertProblem(response, 503, "SERVICE_UNAVAILABLE", "https://campus.edu/problems/service-unavailable");
        }

        @Test
        void otherAppsStillAnswer() throws Exception {
            HttpResponse<String> response = get("/api/v1/platform/ping");

            assertThat(response.statusCode()).isEqualTo(200);
            assertForwardedTo(response, "core-app", "/api/v1/platform/ping");
        }
    }

    // ----- helpers -----

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void assertForwardedTo(HttpResponse<String> response, String app, String path) {
        JsonNode body = json.readTree(response.body());
        assertThat(body.get("app").asString()).isEqualTo(app);
        assertThat(body.get("path").asString()).isEqualTo(path);
    }

    private void assertProblem(HttpResponse<String> response, int status, String code, String type) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        JsonNode body = json.readTree(response.body());
        assertThat(body.get("type").asString()).isEqualTo(type);
        assertThat(body.get("title").asString()).isNotBlank();
        assertThat(body.get("status").asInt()).isEqualTo(status);
        assertThat(body.get("detail").asString()).isNotBlank();
        assertThat(body.get("code").asString()).isEqualTo(code);
        assertThat(body.get("traceId").asString()).matches("[0-9a-f]{32}");
    }

    /**
     * A stub backend on a free port. {@code /api/v1/slow} waits 3 s (longer than the gateway's 1 s
     * response timeout); every other path answers at once with the app name and the path.
     */
    private static HttpServer stub(String app) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/api/v1/slow")) {
                    sleep(3_000);
                }
                byte[] body =
                        "{\"app\":\"%s\",\"path\":\"%s\"}".formatted(app, path).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (IOException gatewayGaveUp) {
                    // The 504 test: the gateway closed the connection before the stub answered.
                } finally {
                    exchange.close();
                }
            });
            // One thread per request, so the slow path does not block the other tests.
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start stub " + app, e);
        }
    }

    private static String uriOf(HttpServer server) {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** A port that was free a moment ago: open it, read its number, close it again. */
    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
