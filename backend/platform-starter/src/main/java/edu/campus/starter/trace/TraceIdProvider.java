package edu.campus.starter.trace;

/**
 * Gives the trace id of the current request: the id that ties together one request's error
 * response, its log lines and its trace in Tempo.
 *
 * <p>{@link MdcTraceIdProvider} reads the id that {@link TraceIdFilter} took from the request's
 * OpenTelemetry span ({@link TraceIds}).
 */
public interface TraceIdProvider {

    /** The current trace id: 32 lowercase hex characters, never null. */
    String traceId();
}
