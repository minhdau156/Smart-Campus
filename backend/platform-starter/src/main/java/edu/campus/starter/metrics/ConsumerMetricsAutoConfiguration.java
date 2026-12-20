package edu.campus.starter.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * Adds {@link ConsumerRecordAgeMeter} to every app with Kafka listeners and metrics. Spring Boot's
 * listener container factory picks up the one {@link RecordInterceptor} bean by itself.
 *
 * <p>{@code afterName}: the app's MeterRegistry beans must exist before {@code @ConditionalOnBean}
 * looks for them.
 */
@AutoConfiguration(
        afterName = "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration")
@ConditionalOnClass({RecordInterceptor.class, MeterRegistry.class})
@ConditionalOnBean(MeterRegistry.class)
public class ConsumerMetricsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(RecordInterceptor.class)
    ConsumerRecordAgeMeter consumerRecordAgeMeter(MeterRegistry registry) {
        return new ConsumerRecordAgeMeter(registry);
    }
}
