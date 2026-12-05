package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.json.MalformedMessageException;
import com.ota.flights.infrastructure.messaging.FailureClassifier.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Failure classification of raw records (ADR-0005 rev 3)")
class FailureClassifierTest {

    @Test
    @DisplayName("a malformed record is non-retryable, even wrapped by the container and with a transient cause below")
    void nonRetryable() {
        var wrapped = new ListenerExecutionFailedException("listener failed",
                new MalformedMessageException("bad", new CannotAcquireLockException("x")));

        assertThat(FailureClassifier.classify(wrapped)).isEqualTo(Kind.NON_RETRYABLE);
    }

    @Test
    @DisplayName("lock timeouts, deadlocks and unavailable databases are transient")
    void transientFailures() {
        assertThat(FailureClassifier.classify(new CannotAcquireLockException("lock_timeout"))).isEqualTo(Kind.TRANSIENT);
        assertThat(FailureClassifier.classify(new PessimisticLockingFailureException("deadlock"))).isEqualTo(Kind.TRANSIENT);
        assertThat(FailureClassifier.classify(new CannotGetJdbcConnectionException("down"))).isEqualTo(Kind.TRANSIENT);
        assertThat(FailureClassifier.classify(new CannotCreateTransactionException("down"))).isEqualTo(Kind.TRANSIENT);
        assertThat(FailureClassifier.classify(new ListenerExecutionFailedException("x",
                new IllegalStateException("y", new ConnectException("refused"))))).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    @DisplayName("anything else, such as a constraint violation or a bug, is OTHER")
    void other() {
        assertThat(FailureClassifier.classify(new DataIntegrityViolationException("dup"))).isEqualTo(Kind.OTHER);
        assertThat(FailureClassifier.classify(new IllegalStateException("bug"))).isEqualTo(Kind.OTHER);
        assertThat(FailureClassifier.classify(new NullPointerException())).isEqualTo(Kind.OTHER);
    }
}
