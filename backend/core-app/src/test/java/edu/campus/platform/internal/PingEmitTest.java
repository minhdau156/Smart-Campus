package edu.campus.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** {@code GET /api/v1/platform/ping?emit=true} in the dev/test profile publishes a probe event (T16). */
@WebMvcTest
@ActiveProfiles("test")
class PingEmitTest {

    static final UUID PROBE_ID = UUID.fromString("0b6f0a52-6a2e-4b39-9d6f-1f1d2c3b4a59");

    /** Records the probes instead of writing them to the database. */
    static class RecordingProbeService extends OutboxProbeService {

        final List<String> notes = new ArrayList<>();

        RecordingProbeService() {
            super(null, null, Clock.fixed(Instant.parse("2026-12-08T08:00:00Z"), ZoneOffset.UTC));
        }

        @Override
        UUID create(String note) {
            notes.add(note);
            return PROBE_ID;
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-08T08:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        RecordingProbeService outboxProbeService() {
            return new RecordingProbeService();
        }
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private RecordingProbeService probes;

    @BeforeEach
    void forgetEarlierProbes() {
        probes.notes.clear();
    }

    @Test
    void ping_emitTrue_publishesOneProbeAndReturnsItsId() {
        var result = mvc.get().uri("/api/v1/platform/ping?emit=true").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.probeId").isEqualTo(PROBE_ID.toString());
        assertThat(probes.notes).containsExactly(OutboxProbeController.PING_EMIT_NOTE);
    }

    @Test
    void ping_emitFalse_isAPlainPingAndPublishesNothing() {
        var result = mvc.get().uri("/api/v1/platform/ping?emit=false").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.app").isEqualTo("core-app");
        assertThat(probes.notes).isEmpty();
    }
}
