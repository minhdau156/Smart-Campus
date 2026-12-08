package edu.campus.gateway;

import edu.campus.kernel.error.ProblemCode;
import edu.campus.starter.problem.ProblemBody;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** Writes the gateway's own error answers as {@link ProblemBody}, the same shape the apps use (spec E1). */
@Component
class ProblemJsonWriter {

    /** Same base as {@link ProblemCode#type()}, for statuses that have no ProblemCode (503, 504). */
    private static final String TYPE_BASE = "https://campus.edu/problems/";

    private final JsonMapper json;

    ProblemJsonWriter(JsonMapper json) {
        this.json = json;
    }

    Mono<Void> write(ServerHttpResponse response, HttpStatusCode status, String detail, String traceId) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        response.getHeaders().set("X-Trace-Id", traceId);
        DataBuffer buffer = response.bufferFactory().wrap(json.writeValueAsBytes(bodyFor(status, detail, traceId)));
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * Temporary trace id, the same format as the apps' (32 hex characters). T16 replaces it with the
     * real OpenTelemetry trace id.
     */
    static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static ProblemBody bodyFor(HttpStatusCode status, String detail, String traceId) {
        ProblemCode known = Arrays.stream(ProblemCode.values())
                .filter(code -> code.status() == status.value())
                .findFirst()
                .orElse(null);
        String code = known != null ? known.name() : codeName(status);
        URI type = known != null
                ? known.type()
                : URI.create(TYPE_BASE + code.toLowerCase(Locale.ROOT).replace('_', '-'));
        String title = known != null ? known.title() : reasonPhrase(status);
        return new ProblemBody(type, title, status.value(), detail, code, traceId, null);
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
}
