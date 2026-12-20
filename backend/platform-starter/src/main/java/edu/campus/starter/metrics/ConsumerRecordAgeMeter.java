package edu.campus.starter.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.kafka.support.KafkaUtils;

/**
 * Kafka consumer lag in seconds (T18, spec B3). For each consumer group and topic it keeps the
 * Kafka timestamp of the last record a listener got. The gauge {@value #METER_NAME} is "now minus
 * that timestamp", worked out again at every Prometheus scrape, so it keeps growing while no newer
 * record arrives.
 *
 * <p>Why not Kafka's own metric: {@code records-lag} counts unread messages, not seconds. A
 * quiet topic also makes this gauge grow, so the alert fires only when both are high: this age over
 * 30 s AND unread messages above 0 (infra/prometheus/alerts.yml).
 */
public class ConsumerRecordAgeMeter implements RecordInterceptor<Object, Object> {

    static final String METER_NAME = "campus.kafka.consumer.record.age";

    private record GroupTopic(String group, String topic) {}

    private final MeterRegistry registry;
    private final Map<GroupTopic, AtomicLong> lastRecordTimes = new ConcurrentHashMap<>();

    public ConsumerRecordAgeMeter(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public ConsumerRecord<Object, Object> intercept(
            ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        if (record.timestamp() == ConsumerRecord.NO_TIMESTAMP) {
            return record;
        }
        GroupTopic key = new GroupTopic(String.valueOf(KafkaUtils.getConsumerGroupId()), record.topic());
        lastRecordTimes.computeIfAbsent(key, this::registerGauge).set(record.timestamp());
        return record;
    }

    private AtomicLong registerGauge(GroupTopic key) {
        AtomicLong lastRecordTime = new AtomicLong();
        Gauge.builder(METER_NAME, lastRecordTime, this::secondsSince)
                .description("Age of the last record a listener of this group got from this topic")
                .baseUnit("seconds")
                .tag("group", key.group())
                .tag("topic", key.topic())
                .register(registry);
        return lastRecordTime;
    }

    private double secondsSince(AtomicLong epochMillis) {
        return (registry.config().clock().wallTime() - epochMillis.get()) / 1000.0;
    }
}
