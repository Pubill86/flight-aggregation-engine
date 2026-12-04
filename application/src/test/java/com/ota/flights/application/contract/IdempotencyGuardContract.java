package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.IdempotencyGuard;
import com.ota.flights.application.port.out.IdempotencyGuard.Reservation;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

public abstract class IdempotencyGuardContract {

    protected abstract IdempotencyGuard guard();

    /** Real stores expire keys; the fake does not. */
    protected boolean expiresKeys() {
        return false;
    }

    @Test
    @DisplayName("acquire, then in progress for others, completed after complete, free again after release")
    void lifecycle() {
        String key = UUID.randomUUID().toString();
        assertThat(guard().tryAcquire(key, Duration.ofMinutes(1))).isEqualTo(Reservation.ACQUIRED);
        assertThat(guard().tryAcquire(key, Duration.ofMinutes(1))).isEqualTo(Reservation.IN_PROGRESS);
        guard().complete(key, Duration.ofMinutes(5));
        assertThat(guard().tryAcquire(key, Duration.ofMinutes(1))).isEqualTo(Reservation.ALREADY_COMPLETED);

        String other = UUID.randomUUID().toString();
        guard().tryAcquire(other, Duration.ofMinutes(1));
        guard().release(other);
        assertThat(guard().tryAcquire(other, Duration.ofMinutes(1))).isEqualTo(Reservation.ACQUIRED);
    }

    @Test
    @DisplayName("an abandoned reservation expires after its TTL")
    void expiry() {
        Assumptions.assumeTrue(expiresKeys(), "store without expiry");
        String key = UUID.randomUUID().toString();
        guard().tryAcquire(key, Duration.ofMillis(200));
        await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(50)).pollInSameThread()
                .until(() -> guard().tryAcquire(key, Duration.ofMinutes(1)) == Reservation.ACQUIRED);
    }
}
