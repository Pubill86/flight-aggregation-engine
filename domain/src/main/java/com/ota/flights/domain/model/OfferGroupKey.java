package com.ota.flights.domain.model;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.UUID;

/** Unit of deduplication: same journey AND same commercial fare (ADR-0002). */
public record OfferGroupKey(ItineraryFingerprint fingerprint, FareAttributes fare) {

    public OfferGroupKey {
        Objects.requireNonNull(fingerprint, "fingerprint");
        Objects.requireNonNull(fare, "fare");
    }

    public String canonicalForm() {
        return fingerprint.value() + "|" + fare.canonicalForm();
    }

    /**
     * Deterministic id of the aggregated offer for this group: the first 128 bits of SHA-256 of the
     * canonical form, formatted as an RFC 9562 version-8 (custom) UUID. Replays yield the same id.
     */
    public FlightOfferId offerId() {
        ByteBuffer hash = ByteBuffer.wrap(ItineraryFingerprint.sha256(canonicalForm()));
        long msb = hash.getLong();
        long lsb = hash.getLong();
        msb = (msb & ~0xF000L) | 0x8000L;                       // version 8
        lsb = (lsb & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L; // IETF variant
        return new FlightOfferId(new UUID(msb, lsb));
    }
}
