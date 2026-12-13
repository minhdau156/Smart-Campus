package edu.campus.starter.trace;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import java.util.UUID;

/**
 * The trace id to show a client: the OpenTelemetry trace id of the current span, so it can be
 * looked up in Tempo. Without the OTel Java agent there is no real span, and a random id in the same
 * format (32 lowercase hex characters) is made up instead.
 */
public final class TraceIds {

    private TraceIds() {}

    public static String currentOrNew() {
        SpanContext span = Span.current().getSpanContext();
        return span.isValid() ? span.getTraceId() : UUID.randomUUID().toString().replace("-", "");
    }
}
