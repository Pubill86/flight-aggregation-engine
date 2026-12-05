package com.ota.flights.infrastructure.messaging;

import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.application.port.out.OfferChangeNotifier;
import com.ota.flights.infrastructure.json.JsonCodec;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Writes changes to {@code outbox_event} in the caller's transaction (the ingestion or maintenance unit of work),
 * so a change is published if and only if it committed (ADR-0005 rev 3). Each change gets its own id.
 */
public class OutboxOfferChangeNotifier implements OfferChangeNotifier {

    private final JdbcTemplate jdbc;
    private final Supplier<UUID> ids;

    public OutboxOfferChangeNotifier(JdbcTemplate jdbc, Supplier<UUID> ids) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    @Override
    public void offersChanged(UUID causationEventId, List<OfferChange> changes) {
        Objects.requireNonNull(causationEventId, "causationEventId");
        if (changes.isEmpty()) {
            return;
        }
        List<Object[]> rows = new ArrayList<>(changes.size());
        for (OfferChange change : changes) {
            UUID changeId = ids.get();
            rows.add(new Object[]{changeId, causationEventId, change.id().value(),
                    JsonCodec.offerChange(changeId, causationEventId, change)});
        }
        jdbc.batchUpdate("INSERT INTO outbox_event (change_id, causation_id, offer_id, payload) VALUES (?, ?, ?, ?::jsonb)",
                rows);
    }
}
