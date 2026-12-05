package com.ota.flights.infrastructure.messaging;

import com.ota.flights.infrastructure.json.MalformedMessageException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.net.ConnectException;
import java.sql.SQLTransientException;

/**
 * Error classes of a failed raw record (ADR-0005 rev 3):
 * <ul>
 *   <li>{@link Kind#NON_RETRYABLE}: the record itself is bad (undecodable, unknown schema version, violates
 *       {@code OfferBatch} invariants); it goes to the dead-letter topic at once;</li>
 *   <li>{@link Kind#TRANSIENT}: the infrastructure is (temporarily) unavailable: lock timeout, deadlock, lost or
 *       refused connection; retried without limit so an outage does not drain the topic into the DLQ;</li>
 *   <li>{@link Kind#OTHER}: anything else (a bug); a few retries, then the DLQ.</li>
 * </ul>
 * The cause chain is searched, because the container wraps listener exceptions.
 */
public final class FailureClassifier {

    public enum Kind { NON_RETRYABLE, TRANSIENT, OTHER }

    private FailureClassifier() {
    }

    public static Kind classify(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof MalformedMessageException || t instanceof DeserializationException) {
                return Kind.NON_RETRYABLE;
            }
        }
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof TransientDataAccessException || t instanceof DataAccessResourceFailureException
                    || t instanceof RecoverableDataAccessException || t instanceof CannotCreateTransactionException
                    || t instanceof SQLTransientException || t instanceof ConnectException) {
                return Kind.TRANSIENT;
            }
        }
        return Kind.OTHER;
    }
}
