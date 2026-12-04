package com.ota.flights.domain.validation;

import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.Itinerary;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.ota.flights.domain.validation.ViolationCode.BROKEN_CONNECTION;
import static com.ota.flights.domain.validation.ViolationCode.CIRCULAR_ROUTE;
import static com.ota.flights.domain.validation.ViolationCode.CONNECTION_TOO_SHORT;
import static com.ota.flights.domain.validation.ViolationCode.IMPLAUSIBLE_DURATION;
import static com.ota.flights.domain.validation.ViolationCode.LAYOVER_TOO_LONG;
import static com.ota.flights.domain.validation.ViolationCode.NON_POSITIVE_DURATION;
import static com.ota.flights.domain.validation.ViolationCode.SAME_ORIGIN_DESTINATION;
import static com.ota.flights.domain.validation.ViolationCode.TOO_MANY_LEGS;

/** Detects dead legs and invalid connections (ADR-0006). Stateless and thread-safe. */
public final class ItineraryValidator {

    private final ValidationPolicy policy;

    public ItineraryValidator(ValidationPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    public ValidationResult validate(Itinerary itinerary) {
        Objects.requireNonNull(itinerary, "itinerary");
        List<Violation> violations = new ArrayList<>();
        List<FlightLeg> legs = itinerary.legs();

        if (legs.size() > policy.maxLegs()) {
            violations.add(Violation.of(TOO_MANY_LEGS,
                    legs.size() + " legs exceed the maximum of " + policy.maxLegs()));
        }
        for (int i = 0; i < legs.size(); i++) {
            validateLeg(legs.get(i), i, violations);
        }
        for (int i = 1; i < legs.size(); i++) {
            validateConnection(legs.get(i - 1), legs.get(i), i, violations);
        }
        validateNoCycles(legs, violations);

        return violations.isEmpty() ? ValidationResult.valid() : new ValidationResult(violations);
    }

    private void validateLeg(FlightLeg leg, int index, List<Violation> violations) {
        if (leg.origin().equals(leg.destination())) {
            violations.add(Violation.ofLeg(SAME_ORIGIN_DESTINATION, index,
                    leg.designator() + " departs and arrives at " + leg.origin()));
        }
        Duration duration = leg.duration();
        if (!duration.isPositive()) {
            violations.add(Violation.ofLeg(NON_POSITIVE_DURATION, index,
                    leg.designator() + " arrives at or before its departure"));
        } else if (duration.compareTo(policy.maxLegDuration()) > 0) {
            violations.add(Violation.ofLeg(IMPLAUSIBLE_DURATION, index,
                    leg.designator() + " lasts " + duration + ", above " + policy.maxLegDuration()));
        }
    }

    private void validateConnection(FlightLeg previous, FlightLeg next, int nextIndex, List<Violation> violations) {
        if (!previous.destination().equals(next.origin())) {
            violations.add(Violation.ofLeg(BROKEN_CONNECTION, nextIndex,
                    previous.designator() + " arrives at " + previous.destination()
                            + " but " + next.designator() + " departs from " + next.origin()));
        }
        Duration layover = Duration.between(previous.arrival(), next.departure());
        if (layover.compareTo(policy.minConnectionTime()) < 0) {
            violations.add(Violation.ofLeg(CONNECTION_TOO_SHORT, nextIndex,
                    "connection of " + layover + " is below the minimum of " + policy.minConnectionTime()));
        } else if (layover.compareTo(policy.maxLayover()) > 0) {
            violations.add(Violation.ofLeg(LAYOVER_TOO_LONG, nextIndex,
                    "layover of " + layover + " exceeds the maximum of " + policy.maxLayover()));
        }
    }

    /** A one-way itinerary must never revisit an airport, including its origin. */
    private void validateNoCycles(List<FlightLeg> legs, List<Violation> violations) {
        if (legs.size() < 2) {
            return; // a single leg returning to its origin is already SAME_ORIGIN_DESTINATION
        }
        Set<AirportCode> visited = new HashSet<>();
        visited.add(legs.getFirst().origin());
        for (int i = 0; i < legs.size(); i++) {
            FlightLeg leg = legs.get(i);
            if (leg.origin().equals(leg.destination())) {
                continue; // reported as a dead leg
            }
            if (!visited.add(leg.destination())) {
                violations.add(Violation.ofLeg(CIRCULAR_ROUTE, i,
                        "route visits " + leg.destination() + " more than once"));
                return;
            }
        }
    }
}
