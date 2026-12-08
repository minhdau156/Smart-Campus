package edu.campus.gateway;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;

/** One Redis for all gateway ITs, the same image as infra/docker-compose.yml. */
final class RedisTestContainer {

    private static final int REDIS_PORT = 6379;

    // Started once per JVM and stopped by Testcontainers' cleanup container (Ryuk) at the end.
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:8.8.4-alpine3.23").withExposedPorts(REDIS_PORT);

    private RedisTestContainer() {}

    static synchronized GenericContainer<?> started() {
        if (!REDIS.isRunning()) {
            REDIS.start();
        }
        return REDIS;
    }

    static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> started().getHost());
        registry.add("spring.data.redis.port", () -> started().getMappedPort(REDIS_PORT));
    }

    static void flushAll() throws Exception {
        started().execInContainer("redis-cli", "FLUSHALL");
    }
}
