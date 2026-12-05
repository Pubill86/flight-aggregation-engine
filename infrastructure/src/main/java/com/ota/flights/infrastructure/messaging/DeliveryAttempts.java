package com.ota.flights.infrastructure.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.listener.RetryListener;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers how often the record now failing on each partition was delivered, so its dead letter can carry the
 * attempt count (ADR-0005 rev 3, DLQ headers). A partition handles one record at a time, so one entry per
 * partition suffices: the map stays bounded by the assigned partitions even for records that later succeed.
 */
public final class DeliveryAttempts implements RetryListener {

    private record Attempt(long offset, int count) {
    }

    private final Map<TopicPartition, Attempt> failing = new ConcurrentHashMap<>();

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
        failing.put(partition(record), new Attempt(record.offset(), deliveryAttempt));
    }

    @Override
    public void recovered(ConsumerRecord<?, ?> record, Exception ex) {
        failing.remove(partition(record));
    }

    /** Deliveries of {@code record} so far; at least 1. */
    public int of(ConsumerRecord<?, ?> record) {
        Attempt attempt = failing.get(partition(record));
        return attempt != null && attempt.offset() == record.offset() ? attempt.count() : 1;
    }

    private static TopicPartition partition(ConsumerRecord<?, ?> record) {
        return new TopicPartition(record.topic(), record.partition());
    }
}
