-- Transactional outbox of read-model changes (ADR-0005 rev 3). Rows are written in the ingestion transaction and
-- relayed in id order by a single active relay; sent rows are purged after 1 day.
CREATE TABLE outbox_event (
    id           bigserial   PRIMARY KEY,
    change_id    uuid        NOT NULL UNIQUE,
    causation_id uuid        NOT NULL,
    offer_id     uuid        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    sent_at      timestamptz
);
CREATE INDEX outbox_event_unsent_idx ON outbox_event (id) WHERE sent_at IS NULL;
CREATE INDEX outbox_event_sent_idx   ON outbox_event (sent_at) WHERE sent_at IS NOT NULL;
