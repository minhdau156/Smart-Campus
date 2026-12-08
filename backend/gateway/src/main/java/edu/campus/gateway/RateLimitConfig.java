package edu.campus.gateway;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The per-IP limit (spec R1). These two beans become the defaults of the RequestRateLimiter filter,
 * which application.yml applies to every route as a default filter.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitConfig.RateLimitProperties.class)
class RateLimitConfig {

    /**
     * {@code campus.gateway.rate-limit.*} in application.yml.
     *
     * @param replenishRate   tokens added to each caller's bucket per second
     * @param burstCapacity   most tokens a bucket holds (the largest burst allowed)
     * @param requestedTokens tokens one request costs
     * @param trustedProxies  CIDR ranges whose X-Forwarded-For header is believed
     */
    @ConfigurationProperties("campus.gateway.rate-limit")
    record RateLimitProperties(
            int replenishRate, int burstCapacity, int requestedTokens, List<String> trustedProxies) {}

    @Bean
    RedisRateLimiter redisRateLimiter(RateLimitProperties limit) {
        return new RedisRateLimiter(limit.replenishRate(), limit.burstCapacity(), limit.requestedTokens());
    }

    @Bean
    KeyResolver trustedProxyIpKeyResolver(RateLimitProperties limit) {
        return new TrustedProxyIpKeyResolver(limit.trustedProxies());
    }
}
