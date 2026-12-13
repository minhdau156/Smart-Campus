package edu.campus.gateway;

import edu.campus.starter.trace.TraceIds;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Gives the gateway's own 429 a problem JSON body ({@code code: RATE_LIMITED}) and a
 * {@code Retry-After} header (spec R1).
 *
 * <p>Spring Cloud Gateway's RequestRateLimiter answers 429 with an empty body by calling
 * {@code setComplete()}. This filter wraps the response first, so that call writes the problem body
 * instead. A 429 sent by an app is proxied with a body ({@code writeWith}) and stays unchanged.
 */
@Component
class RateLimitedProblemFilter implements GlobalFilter, Ordered {

    private final ProblemJsonWriter problems;

    RateLimitedProblemFilter(ProblemJsonWriter problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return chain.filter(exchange.mutate()
                .response(new RateLimitedResponse(exchange.getResponse()))
                .build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * Seconds until the bucket again holds one request's worth of tokens, at least 1. Read from the
     * limiter's own headers, so a route with its own limit gets its own value.
     */
    static long retryAfterSeconds(HttpHeaders limiterHeaders) {
        long replenishRate = positiveOr(limiterHeaders.getFirst(RedisRateLimiter.REPLENISH_RATE_HEADER), 1);
        long requestedTokens = positiveOr(limiterHeaders.getFirst(RedisRateLimiter.REQUESTED_TOKENS_HEADER), 1);
        return Math.max(1, Math.ceilDiv(requestedTokens, replenishRate));
    }

    private static long positiveOr(String header, long fallback) {
        try {
            long value = header == null ? fallback : Long.parseLong(header.trim());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException notANumber) {
            return fallback;
        }
    }

    private final class RateLimitedResponse extends ServerHttpResponseDecorator {

        RateLimitedResponse(ServerHttpResponse delegate) {
            super(delegate);
        }

        @Override
        public Mono<Void> setComplete() {
            if (!HttpStatus.TOO_MANY_REQUESTS.equals(getStatusCode())) {
                return super.setComplete();
            }
            long retryAfter = retryAfterSeconds(getHeaders());
            getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
            String detail = "Too many requests from your address. Retry after " + retryAfter + " second(s).";
            return problems.write(getDelegate(), HttpStatus.TOO_MANY_REQUESTS, detail, TraceIds.currentOrNew());
        }
    }
}
