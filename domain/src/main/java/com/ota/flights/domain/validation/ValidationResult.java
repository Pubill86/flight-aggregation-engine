package com.ota.flights.domain.validation;

import java.util.List;
import java.util.Objects;

/** Outcome of validating an itinerary or offer; collects every violation, not only the first. */
public record ValidationResult(List<Violation> violations) {

    private static final ValidationResult VALID = new ValidationResult(List.of());

    public ValidationResult {
        Objects.requireNonNull(violations, "violations");
        violations = List.copyOf(violations);
    }

    public static ValidationResult valid() {
        return VALID;
    }

    public boolean isValid() {
        return violations.isEmpty();
    }

    public List<ViolationCode> codes() {
        return violations.stream().map(Violation::code).toList();
    }

    public ValidationResult and(ValidationResult other) {
        if (other.isValid()) {
            return this;
        }
        if (isValid()) {
            return other;
        }
        return new ValidationResult(java.util.stream.Stream.concat(violations.stream(), other.violations.stream()).toList());
    }
}
