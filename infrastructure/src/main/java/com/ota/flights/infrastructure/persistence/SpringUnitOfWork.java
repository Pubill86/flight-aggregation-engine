package com.ota.flights.infrastructure.persistence;

import com.ota.flights.application.port.out.UnitOfWork;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * One database transaction at READ COMMITTED (ADR-0007). Lock waits are bounded with {@code SET LOCAL
 * lock_timeout}, which also applies to advisory locks: a group lock not obtained in time throws and rolls the
 * transaction back, so the event is redelivered. Any exception from {@code work} rolls back.
 */
public class SpringUnitOfWork implements UnitOfWork {

    private final TransactionTemplate transactions;
    private final JdbcTemplate jdbc;
    private final String lockTimeout;

    public SpringUnitOfWork(PlatformTransactionManager transactionManager, JdbcTemplate jdbc, Duration lockTimeout) {
        Objects.requireNonNull(transactionManager, "transactionManager");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        if (lockTimeout.isNegative() || lockTimeout.isZero()) {
            throw new IllegalArgumentException("lockTimeout must be positive");
        }
        this.lockTimeout = lockTimeout.toMillis() + "ms";
        this.transactions = new TransactionTemplate(transactionManager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        Objects.requireNonNull(work, "work");
        return transactions.execute(status -> {
            jdbc.execute("SET LOCAL lock_timeout = '" + lockTimeout + "'");
            return work.get();
        });
    }
}
