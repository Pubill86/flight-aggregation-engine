package com.ota.flights.infrastructure.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.UUID;

import static com.ota.flights.infrastructure.web.ApiExceptionHandler.expectation;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ApiExceptionHandler")
class ApiExceptionHandlerTest {

    enum Shape {
        ROUND, SQUARE;

        @Override
        public String toString() {
            return name().toLowerCase();
        }
    }

    @Nested
    @DisplayName("a value of the wrong type is described in client terms, never by a Java type name")
    class Expectation {

        @Test
        @DisplayName("dates, UUIDs and numbers name the expected format")
        void knownTypes() {
            assertThat(expectation(LocalDate.class)).isEqualTo("must be a date in YYYY-MM-DD format");
            assertThat(expectation(UUID.class)).isEqualTo("must be a UUID");
            assertThat(expectation(BigDecimal.class)).isEqualTo("must be a number");
            assertThat(expectation(Double.class)).isEqualTo("must be a number");
        }

        @Test
        @DisplayName("every integral type, boxed or primitive, is a whole number")
        void integralTypes() {
            for (Class<?> type : new Class<?>[] {Integer.class, int.class, Long.class, long.class, Short.class,
                    short.class, Byte.class, byte.class, BigInteger.class}) {
                assertThat(expectation(type)).as(type.getName()).isEqualTo("must be a whole number");
            }
        }

        @Test
        @DisplayName("an enum lists its constant names, not its toString")
        void enumType() {
            assertThat(expectation(Shape.class)).isEqualTo("must be one of ROUND, SQUARE");
        }

        @Test
        @DisplayName("an unknown or missing type gets a neutral message")
        void fallback() {
            assertThat(expectation(null)).isEqualTo("has an invalid value");
            assertThat(expectation(StringBuilder.class)).isEqualTo("has an invalid value");
        }
    }
}
