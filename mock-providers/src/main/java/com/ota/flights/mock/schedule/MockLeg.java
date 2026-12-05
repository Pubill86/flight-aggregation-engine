package com.ota.flights.mock.schedule;

import java.time.OffsetDateTime;

/** Times carry the local offset of their airport (provider contract, ADR-0002). */
public record MockLeg(String carrier, int flightNumber, String from, String to,
                      OffsetDateTime departure, OffsetDateTime arrival) {
}
