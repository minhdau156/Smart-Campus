package edu.campus.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class RateLimitedProblemFilterTest {

    @Test
    void retryAfterSeconds_defaultLimit_isOneSecond() {
        assertThat(RateLimitedProblemFilter.retryAfterSeconds(limiterHeaders("20", "1")))
                .isEqualTo(1);
    }

    @Test
    void retryAfterSeconds_requestCostsMoreThanOneSecondOfTokens_roundsUp() {
        assertThat(RateLimitedProblemFilter.retryAfterSeconds(limiterHeaders("3", "10")))
                .isEqualTo(4);
    }

    @Test
    void retryAfterSeconds_noLimiterHeaders_isOneSecond() {
        assertThat(RateLimitedProblemFilter.retryAfterSeconds(new HttpHeaders()))
                .isEqualTo(1);
    }

    @Test
    void retryAfterSeconds_garbageHeaders_isOneSecond() {
        assertThat(RateLimitedProblemFilter.retryAfterSeconds(limiterHeaders("fast", "-5")))
                .isEqualTo(1);
    }

    private static HttpHeaders limiterHeaders(String replenishRate, String requestedTokens) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-RateLimit-Replenish-Rate", replenishRate);
        headers.set("X-RateLimit-Requested-Tokens", requestedTokens);
        return headers;
    }
}
