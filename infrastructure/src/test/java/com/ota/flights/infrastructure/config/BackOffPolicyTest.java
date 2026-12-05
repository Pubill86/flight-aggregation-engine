package com.ota.flights.infrastructure.config;

import com.ota.flights.infrastructure.messaging.PipelineProperties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Back-off per error class (ADR-0005 rev 3), as configured for the raw-offer container. */
@DisplayName("Raw record back-off policy")
class BackOffPolicyTest {

    private final PipelineProperties defaults = new PipelineProperties(null, null, null, null, null, null, null, null,
            null, null, null);

    private static List<Long> first(BackOff backOff, int n) {
        BackOffExecution execution = backOff.start();
        List<Long> intervals = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            intervals.add(execution.nextBackOff());
        }
        return intervals;
    }

    @Test
    @DisplayName("transient failures: 1 s doubling to 30 s, and never give up")
    void transientFailures() {
        List<Long> intervals = first(PipelineConfiguration.KafkaPipeline.transientBackOff(defaults), 50);

        assertThat(intervals.subList(0, 6)).containsExactly(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L);
        assertThat(intervals.subList(6, 50)).containsOnly(30_000L);
    }

    @Test
    @DisplayName("other failures: 3 retries (1 s, 2 s, 4 s), then the dead-letter topic")
    void otherFailures() {
        assertThat(first(PipelineConfiguration.KafkaPipeline.otherBackOff(defaults), 4))
                .containsExactly(1_000L, 2_000L, 4_000L, BackOffExecution.STOP);
    }

    @Test
    @DisplayName("a back-off longer than max.poll.interval.ms allows is rejected")
    void maxPollInterval() {
        assertThatThrownBy(() -> new PipelineProperties(null, null, null, null, null, null, null, null, null,
                Duration.ofMinutes(10), null)).isInstanceOf(IllegalArgumentException.class);
    }
}
