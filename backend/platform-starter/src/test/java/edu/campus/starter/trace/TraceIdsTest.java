package edu.campus.starter.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

class TraceIdsTest {

    static final String SPAN_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Test
    void currentOrNew_noActiveSpan_returnsANewRandomId() {
        String first = TraceIds.currentOrNew();
        String second = TraceIds.currentOrNew();

        assertThat(first).matches("[0-9a-f]{32}");
        assertThat(second).matches("[0-9a-f]{32}").isNotEqualTo(first);
    }

    @Test
    void currentOrNew_activeSpan_returnsTheSpansTraceId() {
        try (Scope ignored = activeSpan().makeCurrent()) {
            assertThat(TraceIds.currentOrNew()).isEqualTo(SPAN_TRACE_ID);
        }
    }

    static Span activeSpan() {
        return Span.wrap(SpanContext.create(
                SPAN_TRACE_ID, "00f067aa0ba902b7", TraceFlags.getSampled(), TraceState.getDefault()));
    }
}
