-- Read model and ingestion bookkeeping (ADR-0005 rev 3, ADR-0007).
-- Amounts are unconstrained numeric so a BigDecimal's scale survives a round trip.
-- Leg times are stored as ISO-8601 strings with their offsets inside jsonb, so OffsetDateTime round-trips exactly.

-- One provider quote. Key: (provider, provider_offer_id). group_id = OfferGroupKey.offerId().
CREATE TABLE provider_offer (
    provider          varchar(64)  NOT NULL,
    provider_offer_id varchar(128) NOT NULL,
    group_id          uuid         NOT NULL,
    fingerprint       char(64)     NOT NULL,
    cabin             varchar(16)  NOT NULL,
    checked_bags      integer      NOT NULL CHECK (checked_bags >= 0),
    refundable        boolean      NOT NULL,
    origin            char(3)      NOT NULL,
    destination       char(3)      NOT NULL,
    departure_date    date         NOT NULL,
    first_departure   timestamptz  NOT NULL,
    legs              jsonb        NOT NULL,
    base_amount       numeric      NOT NULL CHECK (base_amount >= 0),
    base_currency     char(3)      NOT NULL,
    fetched_at        timestamptz  NOT NULL,
    PRIMARY KEY (provider, provider_offer_id)
);

CREATE INDEX provider_offer_group_idx     ON provider_offer (group_id);
CREATE INDEX provider_offer_route_idx     ON provider_offer (provider, origin, destination, departure_date);
CREATE INDEX provider_offer_fetched_idx   ON provider_offer (fetched_at);
CREATE INDEX provider_offer_departure_idx ON provider_offer (first_departure);

-- Aggregated offer: one per group. Searchable columns are denormalized from the payload.
CREATE TABLE flight_offer (
    id              uuid        PRIMARY KEY,
    origin          char(3)     NOT NULL,
    destination     char(3)     NOT NULL,
    departure_date  date        NOT NULL,
    first_departure timestamptz NOT NULL,
    final_amount    numeric     NOT NULL CHECK (final_amount >= 0),
    final_currency  char(3)     NOT NULL,
    carriers        text[]      NOT NULL,
    rates_version   bigint      NOT NULL DEFAULT 0,
    payload         jsonb       NOT NULL,
    updated_at      timestamptz NOT NULL DEFAULT now()
);

-- Keyset search (ADR-0004): route + date equality, then (final_amount, id) in either direction.
CREATE INDEX flight_offer_search_idx  ON flight_offer (origin, destination, departure_date, final_amount, id);
CREATE INDEX flight_offer_price_idx   ON flight_offer (final_amount, id);
CREATE INDEX flight_offer_carrier_idx ON flight_offer USING gin (carriers);
-- Re-pricing pages through outdated offers in id order (ADR-0005 rev 3, issue 3) on the primary key: it runs
-- after a rates bump, when most rows are outdated, so an extra (rates_version, id) index would not be used.

-- Durable idempotency (ADR-0007): retention 15 days.
CREATE TABLE processed_event (
    event_id     uuid        PRIMARY KEY,
    processed_at timestamptz NOT NULL
);
CREATE INDEX processed_event_at_idx ON processed_event (processed_at);

-- Snapshot high-water mark per (provider, route) (ADR-0005 rev 3, issue 1).
CREATE TABLE provider_route_snapshot (
    provider       varchar(64) NOT NULL,
    origin         char(3)     NOT NULL,
    destination    char(3)     NOT NULL,
    departure_date date        NOT NULL,
    fetched_at     timestamptz NOT NULL,
    PRIMARY KEY (provider, origin, destination, departure_date)
);
CREATE INDEX provider_route_snapshot_date_idx ON provider_route_snapshot (departure_date);

CREATE TABLE aggregation_job (
    id             uuid        PRIMARY KEY,
    origin         char(3)     NOT NULL,
    destination    char(3)     NOT NULL,
    departure_date date        NOT NULL,
    status         varchar(16) NOT NULL,
    outcomes       jsonb       NOT NULL,
    failure_reason text,
    created_at     timestamptz NOT NULL,
    completed_at   timestamptz,
    CHECK ((status IN ('COMPLETED', 'PARTIAL', 'FAILED')) = (completed_at IS NOT NULL))
);
CREATE INDEX aggregation_job_unfinished_idx ON aggregation_job (created_at) WHERE completed_at IS NULL;
CREATE INDEX aggregation_job_finished_idx   ON aggregation_job (completed_at) WHERE completed_at IS NOT NULL;

-- Highest exchange-rates version ever configured (ADR-0005 rev 3, issue 3): a single row.
CREATE TABLE rates_version (
    id      smallint PRIMARY KEY CHECK (id = 1),
    version bigint   NOT NULL CHECK (version >= 0)
);
