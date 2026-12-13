package edu.campus.starter.trace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Trace id per request: runs first for every request and
 * <ol>
 *   <li>takes the OpenTelemetry trace id of the request's span (set by the OTel Java agent), or
 *       makes up one in the same format when no agent is attached ({@link TraceIds});
 *   <li>puts it in the logging MDC under {@code traceId}, so log lines of this request can show it;
 *   <li>sends it back in the {@code X-Trace-Id} response header, also when there is no error.
 * </ol>
 * MDC ("mapped diagnostic context") = a per-thread map that the logger can print with every line.
 */
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = TraceIds.currentOrNew();
        MDC.put(MDC_KEY, traceId);
        // Set before the controller runs: once the body is written, headers can no longer be added.
        response.setHeader(HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY); // the thread goes back to the pool and must not keep this id
        }
    }
}
