package edu.campus.gateway;

import edu.campus.kernel.error.ProblemCode;
import edu.campus.starter.problem.ProblemBody;
import java.net.ConnectException;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns every error the gateway itself hits into problem JSON (the same {@link ProblemBody} as the
 * apps, spec E1), never Spring's HTML error page.
 *
 * <table>
 *   <caption>What the client gets</caption>
 *   <tr><th>Situation</th><th>Status / code</th></tr>
 *   <tr><td>no route for the path</td><td>404 NOT_FOUND</td></tr>
 *   <tr><td>the app is down (connection refused or connect timeout)</td><td>503 SERVICE_UNAVAILABLE</td></tr>
 *   <tr><td>the app did not answer in time (response timeout)</td><td>504 GATEWAY_TIMEOUT</td></tr>
 *   <tr><td>another error with an HTTP status</td><td>that status</td></tr>
 *   <tr><td>anything else</td><td>500 INTERNAL_ERROR</td></tr>
 * </table>
 *
 * <p>Errors that an app answers itself (its own 404, 409, ...) are not errors for the gateway: they
 * pass through unchanged, already as problem JSON.
 *
 * <p>{@code @Order(-2)}: runs before Spring Boot's own handler (order -1), which would write HTML
 * for a browser and 500 for a refused connection.
 */
@Component
@Order(-2)
class GatewayProblemHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayProblemHandler.class);

    /** Same base as {@link ProblemCode#type()}, for statuses that have no ProblemCode (503, 504). */
    private static final String TYPE_BASE = "https://campus.edu/problems/";

    private final JsonMapper json;

    GatewayProblemHandler(JsonMapper json) {
        this.json = json;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // Part of the answer is already on its way to the client: too late to change it.
            return Mono.error(error);
        }
        HttpStatusCode status = statusFor(error);
        String traceId = newTraceId();
        String request = exchange.getRequest().getMethod() + " "
                + exchange.getRequest().getPath().value();
        if (status.is5xxServerError()) {
            // The cause (which app, which address) goes to the log only, never to the client.
            log.warn("{} -> {} ({}), traceId={}", request, status.value(), error.toString(), traceId);
        }

        ProblemBody body = bodyFor(status, request, traceId);
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        response.getHeaders().set("X-Trace-Id", traceId);
        DataBuffer buffer = response.bufferFactory().wrap(json.writeValueAsBytes(body));
        return response.writeWith(Mono.just(buffer));
    }

    /** Picks the status from the error, looking through its causes (Netty wraps them). */
    static HttpStatusCode statusFor(Throwable error) {
        if (error instanceof ResponseStatusException withStatus) {
            // No route (404) and the gateway's own response timeout (504) arrive like this.
            return withStatus.getStatusCode();
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException) {
                // Connection refused, or Netty's ConnectTimeoutException (a subclass): app is down.
                return HttpStatus.SERVICE_UNAVAILABLE;
            }
            if (cause instanceof TimeoutException) {
                return HttpStatus.GATEWAY_TIMEOUT;
            }
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private static ProblemBody bodyFor(HttpStatusCode status, String request, String traceId) {
        ProblemCode known = Arrays.stream(ProblemCode.values())
                .filter(code -> code.status() == status.value())
                .findFirst()
                .orElse(null);
        String code = known != null ? known.name() : codeName(status);
        URI type = known != null
                ? known.type()
                : URI.create(TYPE_BASE + code.toLowerCase(Locale.ROOT).replace('_', '-'));
        String title = known != null ? known.title() : reasonPhrase(status);
        return new ProblemBody(type, title, status.value(), detailFor(status, request, traceId), code, traceId, null);
    }

    private static String detailFor(HttpStatusCode status, String request, String traceId) {
        return switch (status.value()) {
            case 404 -> "No route for " + request;
            case 503 -> "The service behind " + request + " is not reachable. Try again later.";
            case 504 -> "The service behind " + request + " did not answer in time.";
            default ->
                "The gateway could not handle " + request + ". Quote traceId " + traceId + " when you report it.";
        };
    }

    /** Code for a status without a ProblemCode, e.g. 503 -> SERVICE_UNAVAILABLE. */
    private static String codeName(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.name() : "HTTP_" + status.value();
    }

    private static String reasonPhrase(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.getReasonPhrase() : "HTTP " + status.value();
    }

    /**
     * Temporary trace id, the same format as the apps' (32 hex characters). T16 replaces it with the
     * real OpenTelemetry trace id.
     */
    private static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
