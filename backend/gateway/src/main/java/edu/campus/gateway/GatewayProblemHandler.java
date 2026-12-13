package edu.campus.gateway;

import edu.campus.starter.problem.ProblemBody;
import edu.campus.starter.trace.TraceIds;
import java.net.ConnectException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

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

    private final ProblemJsonWriter problems;

    GatewayProblemHandler(ProblemJsonWriter problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // Part of the answer is already on its way to the client: too late to change it.
            return Mono.error(error);
        }
        HttpStatusCode status = statusFor(error);
        String traceId = TraceIds.currentOrNew();
        String request = exchange.getRequest().getMethod() + " "
                + exchange.getRequest().getPath().value();
        if (status.is5xxServerError()) {
            // The cause (which app, which address) goes to the log only, never to the client.
            log.warn("{} -> {} ({}), traceId={}", request, status.value(), error.toString(), traceId);
        }

        return problems.write(response, status, detailFor(status, request, traceId), traceId);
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

    private static String detailFor(HttpStatusCode status, String request, String traceId) {
        return switch (status.value()) {
            case 404 -> "No route for " + request;
            case 503 -> "The service behind " + request + " is not reachable. Try again later.";
            case 504 -> "The service behind " + request + " did not answer in time.";
            default ->
                "The gateway could not handle " + request + ". Quote traceId " + traceId + " when you report it.";
        };
    }
}
