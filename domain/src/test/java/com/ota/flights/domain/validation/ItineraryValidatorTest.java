package com.ota.flights.domain.validation;

import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.Itinerary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.ota.flights.domain.TestData.T0;
import static com.ota.flights.domain.TestData.direct;
import static com.ota.flights.domain.TestData.leg;
import static com.ota.flights.domain.TestData.oneStop;
import static com.ota.flights.domain.validation.ViolationCode.BROKEN_CONNECTION;
import static com.ota.flights.domain.validation.ViolationCode.CIRCULAR_ROUTE;
import static com.ota.flights.domain.validation.ViolationCode.CONNECTION_TOO_SHORT;
import static com.ota.flights.domain.validation.ViolationCode.IMPLAUSIBLE_DURATION;
import static com.ota.flights.domain.validation.ViolationCode.LAYOVER_TOO_LONG;
import static com.ota.flights.domain.validation.ViolationCode.NON_POSITIVE_DURATION;
import static com.ota.flights.domain.validation.ViolationCode.SAME_ORIGIN_DESTINATION;
import static com.ota.flights.domain.validation.ViolationCode.TOO_MANY_LEGS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ItineraryValidator (ADR-0006)")
class ItineraryValidatorTest {

    private final ItineraryValidator validator = new ItineraryValidator(ValidationPolicy.defaults());

    private static Itinerary itinerary(FlightLeg... legs) {
        return new Itinerary(List.of(legs));
    }

    /** Two-leg MAD-LHR-JFK itinerary with the given layover. */
    private static Itinerary withLayover(Duration layover) {
        FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
        FlightLeg second = leg("BA", "117", "LHR", "JFK", first.arrival().plus(layover), Duration.ofHours(8));
        return itinerary(first, second);
    }

    @Nested
    @DisplayName("base cases")
    class Valid {

        @Test
        @DisplayName("a direct flight is valid")
        void direct_isValid() {
            assertThat(validator.validate(direct()).isValid()).isTrue();
            assertThat(validator.validate(direct()).violations()).isEmpty();
        }

        @Test
        @DisplayName("a correctly connected one-stop itinerary is valid")
        void oneStop_isValid() {
            assertThat(validator.validate(oneStop()).isValid()).isTrue();
        }

        @Test
        @DisplayName("a layover exactly at the minimum connection time is valid (boundary)")
        void layoverAtMinimum() {
            assertThat(validator.validate(withLayover(Duration.ofMinutes(45))).isValid()).isTrue();
        }

        @Test
        @DisplayName("a layover exactly at the maximum is valid (boundary)")
        void layoverAtMaximum() {
            assertThat(validator.validate(withLayover(Duration.ofHours(24))).isValid()).isTrue();
        }

        @Test
        @DisplayName("a leg exactly at the maximum leg duration is valid (boundary)")
        void legAtMaximumDuration() {
            assertThat(validator.validate(itinerary(leg("QF", "1", "SYD", "LHR", T0, Duration.ofHours(20)))).isValid())
                    .isTrue();
        }
    }

    @Nested
    @DisplayName("dead legs")
    class DeadLegs {

        @Test
        @DisplayName("origin equal to destination")
        void sameOriginDestination() {
            ValidationResult result = validator.validate(itinerary(leg("IB", "1", "MAD", "MAD", T0, Duration.ofHours(1))));
            assertThat(result.codes()).contains(SAME_ORIGIN_DESTINATION);
        }

        @Test
        @DisplayName("arrival equal to departure")
        void zeroDuration() {
            ValidationResult result = validator.validate(itinerary(leg("IB", "1", "MAD", "BCN", T0, Duration.ZERO)));
            assertThat(result.codes()).containsExactly(NON_POSITIVE_DURATION);
        }

        @Test
        @DisplayName("arrival before departure")
        void negativeDuration() {
            ValidationResult result = validator.validate(itinerary(leg("IB", "1", "MAD", "BCN", T0, Duration.ofMinutes(-30))));
            assertThat(result.codes()).containsExactly(NON_POSITIVE_DURATION);
        }

        @Test
        @DisplayName("implausibly long leg")
        void implausibleDuration() {
            ValidationResult result = validator.validate(itinerary(leg("IB", "1", "MAD", "BCN", T0, Duration.ofHours(20).plusMinutes(1))));
            assertThat(result.codes()).containsExactly(IMPLAUSIBLE_DURATION);
        }

        @Test
        @DisplayName("a dead leg anywhere invalidates the whole itinerary and names the leg")
        void deadLegInConnection() {
            FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
            FlightLeg dead = leg("BA", "117", "LHR", "JFK", first.arrival().plusHours(2), Duration.ZERO);
            ValidationResult result = validator.validate(itinerary(first, dead));
            assertThat(result.isValid()).isFalse();
            assertThat(result.violations()).singleElement()
                    .satisfies(v -> assertThat(v.legIndex()).isEqualTo(1));
        }
    }

    @Nested
    @DisplayName("invalid connections")
    class Connections {

        @Test
        @DisplayName("previous destination does not match next origin")
        void brokenChain() {
            FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
            FlightLeg second = leg("BA", "117", "LGW", "JFK", first.arrival().plusHours(2), Duration.ofHours(8));
            assertThat(validator.validate(itinerary(first, second)).codes()).containsExactly(BROKEN_CONNECTION);
        }

        @Test
        @DisplayName("next leg departs before the previous one lands")
        void overlappingLegs() {
            FlightLeg first = leg("IB", "3170", "MAD", "LHR", T0, Duration.ofMinutes(150));
            FlightLeg second = leg("BA", "117", "LHR", "JFK", first.arrival().minusMinutes(10), Duration.ofHours(8));
            assertThat(validator.validate(itinerary(first, second)).codes()).containsExactly(CONNECTION_TOO_SHORT);
        }

        @Test
        @DisplayName("layover one minute below minimum connection time")
        void tooShort() {
            assertThat(validator.validate(withLayover(Duration.ofMinutes(44))).codes()).containsExactly(CONNECTION_TOO_SHORT);
        }

        @Test
        @DisplayName("layover one minute above the maximum")
        void tooLong() {
            assertThat(validator.validate(withLayover(Duration.ofHours(24).plusMinutes(1))).codes())
                    .containsExactly(LAYOVER_TOO_LONG);
        }

        @Test
        @DisplayName("route that returns to its origin")
        void returnsToOrigin() {
            FlightLeg out = leg("IB", "1", "MAD", "BCN", T0, Duration.ofHours(1));
            FlightLeg back = leg("IB", "2", "BCN", "MAD", out.arrival().plusHours(1), Duration.ofHours(1));
            assertThat(validator.validate(itinerary(out, back)).codes()).containsExactly(CIRCULAR_ROUTE);
        }

        @Test
        @DisplayName("route that visits an intermediate airport twice")
        void loopThroughHub() {
            FlightLeg a = leg("IB", "1", "MAD", "BCN", T0, Duration.ofHours(1));
            FlightLeg b = leg("IB", "2", "BCN", "PMI", a.arrival().plusHours(1), Duration.ofHours(1));
            FlightLeg c = leg("IB", "3", "PMI", "BCN", b.arrival().plusHours(1), Duration.ofHours(1));
            FlightLeg d = leg("IB", "4", "BCN", "LHR", c.arrival().plusHours(1), Duration.ofHours(2));
            assertThat(validator.validate(itinerary(a, b, c, d)).codes()).containsExactly(CIRCULAR_ROUTE);
        }

        @Test
        @DisplayName("more legs than allowed")
        void tooManyLegs() {
            FlightLeg a = leg("IB", "1", "MAD", "BCN", T0, Duration.ofHours(1));
            FlightLeg b = leg("IB", "2", "BCN", "PMI", a.arrival().plusHours(1), Duration.ofHours(1));
            FlightLeg c = leg("IB", "3", "PMI", "LHR", b.arrival().plusHours(1), Duration.ofHours(1));
            FlightLeg d = leg("IB", "4", "LHR", "JFK", c.arrival().plusHours(1), Duration.ofHours(1));
            FlightLeg e = leg("IB", "5", "JFK", "LAX", d.arrival().plusHours(1), Duration.ofHours(1));
            assertThat(validator.validate(itinerary(a, b, c, d, e)).codes()).containsExactly(TOO_MANY_LEGS);
        }
    }

    @Test
    @DisplayName("reports every violation, not only the first one")
    void collectsAllViolations() {
        FlightLeg dead = leg("IB", "1", "MAD", "MAD", T0, Duration.ZERO);
        FlightLeg broken = leg("BA", "2", "LHR", "JFK", T0.plusMinutes(10), Duration.ofHours(8));
        assertThat(validator.validate(itinerary(dead, broken)).codes())
                .contains(SAME_ORIGIN_DESTINATION, NON_POSITIVE_DURATION, BROKEN_CONNECTION, CONNECTION_TOO_SHORT);
    }

    @Test
    @DisplayName("thresholds come from the policy, so business can tune them")
    void configurablePolicy() {
        ValidationPolicy strict = new ValidationPolicy(Duration.ofMinutes(120), Duration.ofHours(6),
                Duration.ofHours(20), 2);
        ItineraryValidator strictValidator = new ItineraryValidator(strict);
        assertThat(strictValidator.validate(oneStop()).codes()).containsExactly(CONNECTION_TOO_SHORT);
        assertThat(validator.validate(oneStop()).isValid()).isTrue();
    }

    @Nested
    @DisplayName("ValidationPolicy")
    class PolicyInvariants {

        @Test
        @DisplayName("defaults match ADR-0006")
        void defaults() {
            ValidationPolicy p = ValidationPolicy.defaults();
            assertThat(p.minConnectionTime()).isEqualTo(Duration.ofMinutes(45));
            assertThat(p.maxLayover()).isEqualTo(Duration.ofHours(24));
            assertThat(p.maxLegDuration()).isEqualTo(Duration.ofHours(20));
            assertThat(p.maxLegs()).isEqualTo(4);
        }

        @Test
        @DisplayName("rejects negative or inconsistent thresholds")
        void rejectsInconsistent() {
            assertThatThrownBy(() -> new ValidationPolicy(Duration.ofMinutes(-1), Duration.ofHours(1), Duration.ofHours(1), 2))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ValidationPolicy(Duration.ofHours(2), Duration.ofHours(1), Duration.ofHours(1), 2))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ValidationPolicy(Duration.ZERO, Duration.ofHours(1), Duration.ZERO, 2))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ValidationPolicy(Duration.ZERO, Duration.ofHours(1), Duration.ofHours(1), 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
