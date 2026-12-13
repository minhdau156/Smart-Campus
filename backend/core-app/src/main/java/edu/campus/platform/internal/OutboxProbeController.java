package edu.campus.platform.internal;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dev/test only (T7 outbox spike): lets a developer try the outbox by hand.
 * {@code curl -X POST "localhost:8081/api/v1/platform/outbox-probe?note=hi"} creates a probe; its
 * event then shows up on the Kafka topic {@code platform.probe}.
 */
@Hidden // a dev tool, not part of the API: left out of the OpenAPI docs (T9)
@RestController
@Profile({"dev", "test"})
class OutboxProbeController {

    private final OutboxProbeService probes;

    OutboxProbeController(OutboxProbeService probes) {
        this.probes = probes;
    }

    static final String PING_EMIT_NOTE = "ping?emit=true";

    /**
     * {@code GET /api/v1/platform/ping?emit=true}: publishes one probe event, which
     * notification-service consumes. Used to see one trace across gateway, core-app, Kafka and
     * notification-service in Tempo (T16). Without the dev/test profile this handler does not exist,
     * and the same URL is a plain ping (PingController).
     */
    @GetMapping(path = "/api/v1/platform/ping", params = "emit=true")
    Map<String, UUID> pingAndEmit() {
        return Map.of("probeId", probes.create(PING_EMIT_NOTE));
    }

    @PostMapping("/api/v1/platform/outbox-probe")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> create(@RequestParam(defaultValue = "manual probe") String note) {
        return Map.of("id", probes.create(note));
    }
}
