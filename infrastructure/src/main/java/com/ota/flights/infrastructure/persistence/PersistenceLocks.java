package com.ota.flights.infrastructure.persistence;

import com.ota.flights.domain.model.OfferGroupKey;

/**
 * Advisory lock ids. Group locks use the single-bigint key space; job locks (one maintenance runner, one outbox
 * relay) use the two-int key space, which PostgreSQL keeps apart, so the two can never collide.
 */
public final class PersistenceLocks {

    /** Class id of the two-int application locks. */
    public static final int APPLICATION_LOCK_CLASS = 0x0F1A_0001;
    public static final int MAINTENANCE = 1;
    public static final int OUTBOX_RELAY = 2;

    private PersistenceLocks() {
    }

    /** The top 64 bits of the group's offer id: a prefix of SHA-256, so collisions are negligible (and harmless). */
    public static long groupLockId(OfferGroupKey group) {
        return group.offerId().value().getMostSignificantBits();
    }
}
