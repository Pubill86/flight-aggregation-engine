package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.UnitOfWork;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Behaviour every {@link UnitOfWork} must have (ADR-0007). Subclasses provide a store to write a marker to;
 * stores that cannot roll back (the in-memory fake) skip the rollback rules.
 */
public abstract class UnitOfWorkContract {

    protected abstract UnitOfWork unitOfWork();

    /** Writes {@code marker} durably in the current transaction, if any. */
    protected abstract void write(String marker);

    /** Whether {@code marker} is visible outside any transaction. */
    protected abstract boolean written(String marker);

    protected boolean rollsBack() {
        return true;
    }

    private static String marker() {
        return UUID.randomUUID().toString();
    }

    @Test
    @DisplayName("returns the work's result and commits its writes")
    void commits() {
        String marker = marker();

        String result = unitOfWork().inTransaction(() -> {
            write(marker);
            return "done";
        });

        assertThat(result).isEqualTo("done");
        assertThat(written(marker)).isTrue();
    }

    @Test
    @DisplayName("rethrows the work's exception unchanged")
    void rethrows() {
        IllegalStateException failure = new IllegalStateException("boom");

        assertThatThrownBy(() -> unitOfWork().inTransaction(() -> {
            throw failure;
        })).isSameAs(failure);
    }

    @Test
    @DisplayName("an exception rolls back every write of the unit")
    void rollsBackOnException() {
        Assumptions.assumeTrue(rollsBack(), "store without rollback");
        String first = marker();
        String second = marker();

        assertThatThrownBy(() -> unitOfWork().inTransaction(() -> {
            write(first);
            write(second);
            throw new IllegalStateException("boom");
        })).hasMessage("boom");

        assertThat(written(first)).isFalse();
        assertThat(written(second)).isFalse();
    }

    @Test
    @DisplayName("a nested unit joins the outer one: a failure after it rolls back its writes too")
    void nestedJoins() {
        Assumptions.assumeTrue(rollsBack(), "store without rollback");
        String inner = marker();

        assertThatThrownBy(() -> unitOfWork().inTransaction(() -> {
            unitOfWork().inTransaction(() -> {
                write(inner);
                return null;
            });
            throw new IllegalStateException("outer fails");
        })).hasMessage("outer fails");

        assertThat(written(inner)).isFalse();
    }
}
