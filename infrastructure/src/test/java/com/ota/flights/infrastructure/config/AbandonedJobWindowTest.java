package com.ota.flights.infrastructure.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The abandoned-job sweeper measures from creation, so its window must cover the longest wait in the queue. */
@DisplayName("Abandoned-job window")
class AbandonedJobWindowTest {

    private static final Duration DEADLINE = Duration.ofSeconds(12);

    @Test
    @DisplayName("defaults (8 threads, queue 100, 12 s deadline): the last queued job waits 13 rounds and runs 1 more")
    void coversTheFullQueue() {
        Duration window = ApplicationConfiguration.abandonedAfter(DEADLINE, 8, 100);

        Duration lastQueuedJobFinishes = DEADLINE.multipliedBy(100 / 8 + 1 + 1); // 13 rounds of waiting, then its own run
        assertThat(window).isGreaterThan(lastQueuedJobFinishes).isEqualTo(Duration.ofSeconds(228));
    }

    @Test
    @DisplayName("without a queue the window is one deadline plus the one-minute margin")
    void noQueue() {
        assertThat(ApplicationConfiguration.abandonedAfter(DEADLINE, 8, 0)).isEqualTo(Duration.ofSeconds(72));
    }
}
