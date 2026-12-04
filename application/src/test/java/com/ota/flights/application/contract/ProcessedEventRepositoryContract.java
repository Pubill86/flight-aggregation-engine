package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.ProcessedEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static com.ota.flights.application.Fixtures.CLOCK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public abstract class ProcessedEventRepositoryContract {

    protected abstract ProcessedEventRepository repository();

    @Test
    @DisplayName("a recorded event exists; an unknown one does not")
    void exists() {
        UUID id = UUID.randomUUID();
        repository().record(id, CLOCK.instant());
        assertThat(repository().exists(id)).isTrue();
        assertThat(repository().exists(UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("recording the same event twice must fail (unique constraint), never be silently ignored")
    void duplicateFails() {
        UUID id = UUID.randomUUID();
        repository().record(id, CLOCK.instant());
        assertThatThrownBy(() -> repository().record(id, CLOCK.instant())).isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("housekeeping deletes records older than the cutoff, at most limit per call")
    void retention() {
        UUID old1 = UUID.randomUUID();
        UUID old2 = UUID.randomUUID();
        UUID recent = UUID.randomUUID();
        repository().record(old1, CLOCK.instant());
        repository().record(old2, CLOCK.instant());
        repository().record(recent, CLOCK.instant().plus(Duration.ofDays(2)));

        assertThat(repository().deleteRecordedBefore(CLOCK.instant().plus(Duration.ofDays(1)), 1)).isEqualTo(1);
        assertThat(repository().deleteRecordedBefore(CLOCK.instant().plus(Duration.ofDays(1)), 10)).isEqualTo(1);
        assertThat(repository().exists(old1) || repository().exists(old2)).isFalse();
        assertThat(repository().exists(recent)).isTrue();
    }
}
