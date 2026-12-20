package edu.campus.starter.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.KafkaUtils;

class ConsumerRecordAgeMeterTest {

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final ConsumerRecordAgeMeter meter = new ConsumerRecordAgeMeter(registry);

    @BeforeEach
    void runAsListenerOfGroup() {
        KafkaUtils.setConsumerGroupId("notification.probe");
    }

    @AfterEach
    void clearGroup() {
        KafkaUtils.clearConsumerGroupId();
    }

    private static ConsumerRecord<Object, Object> recordWrittenAt(String topic, long timestamp) {
        return new ConsumerRecord<>(
                topic, 0, 0L, timestamp, TimestampType.CREATE_TIME, 0, 0, "key", "value", new RecordHeaders(), null);
    }

    private double ageOf(String topic) {
        Gauge gauge = registry.get(ConsumerRecordAgeMeter.METER_NAME)
                .tag("group", "notification.probe")
                .tag("topic", topic)
                .gauge();
        return gauge.value();
    }

    @Test
    void intercept_recordWrittenTenSecondsAgo_ageIsTenSeconds() {
        long now = clock.wallTime();

        meter.intercept(recordWrittenAt("platform.probe", now - 10_000), null);

        assertThat(ageOf("platform.probe")).isEqualTo(10.0);
    }

    @Test
    void intercept_noNewRecord_ageGrowsWithTime() {
        meter.intercept(recordWrittenAt("platform.probe", clock.wallTime()), null);

        clock.add(Duration.ofSeconds(45));

        assertThat(ageOf("platform.probe")).isEqualTo(45.0);
    }

    @Test
    void intercept_newerRecord_replacesTheOlderOne() {
        long now = clock.wallTime();
        meter.intercept(recordWrittenAt("platform.probe", now - 60_000), null);

        meter.intercept(recordWrittenAt("platform.probe", now - 2_000), null);

        assertThat(ageOf("platform.probe")).isEqualTo(2.0);
    }

    @Test
    void intercept_twoTopics_oneGaugeEach() {
        long now = clock.wallTime();

        meter.intercept(recordWrittenAt("platform.probe", now - 1_000), null);
        meter.intercept(recordWrittenAt("registration.seat", now - 5_000), null);

        assertThat(ageOf("platform.probe")).isEqualTo(1.0);
        assertThat(ageOf("registration.seat")).isEqualTo(5.0);
    }

    @Test
    void intercept_recordWithoutTimestamp_addsNoGauge() {
        meter.intercept(recordWrittenAt("platform.probe", ConsumerRecord.NO_TIMESTAMP), null);

        assertThat(registry.find(ConsumerRecordAgeMeter.METER_NAME).gauges()).isEmpty();
    }

    @Test
    void intercept_anyRecord_returnsItUnchanged() {
        ConsumerRecord<Object, Object> record = recordWrittenAt("platform.probe", clock.wallTime());

        assertThat(meter.intercept(record, null)).isSameAs(record);
    }
}
