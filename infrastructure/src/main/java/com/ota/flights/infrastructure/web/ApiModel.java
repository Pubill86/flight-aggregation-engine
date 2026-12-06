package com.ota.flights.infrastructure.web;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.job.JobStatus;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.in.SearchPage;
import com.ota.flights.application.port.out.OfferChange;
import com.ota.flights.domain.model.FlightLeg;
import com.ota.flights.domain.model.FlightOffer;
import com.ota.flights.domain.model.Money;

import java.time.Instant;
import java.util.List;

/**
 * JSON representations of the REST API (ADR-0008). Domain types never reach JSON: each record is built from them
 * here. Amounts are decimal strings ({@code "123.40"}) so clients never round them; times are ISO-8601 strings, leg
 * times with the provider's offset.
 */
public final class ApiModel {

    private ApiModel() {
    }

    public record MoneyDto(String amount, String currency) {
        static MoneyDto of(Money money) {
            return money == null ? null : new MoneyDto(money.amount().toPlainString(), money.currency().getCurrencyCode());
        }
    }

    public record LegDto(String carrier, String flightNumber, String origin, String destination, String departure,
                         String arrival) {
        static LegDto of(FlightLeg leg) {
            return new LegDto(leg.carrier().value(), leg.flightNumber().value(), leg.origin().value(),
                    leg.destination().value(), leg.departure().toString(), leg.arrival().toString());
        }
    }

    public record FareDto(String cabin, int checkedBags, boolean refundable) {
    }

    /**
     * The cheapest offer of its group: {@code offerCount} provider quotes for the same itinerary and fare were
     * compared and this one won ({@code cheapestOfGroup} is always true; it is explicit for clients).
     */
    public record FlightOfferDto(String id, String origin, String destination, String departureDate,
                                 List<LegDto> legs, FareDto fare, String provider, MoneyDto basePrice,
                                 MoneyDto markup, MoneyDto finalPrice, int offerCount, boolean cheapestOfGroup) {
        static FlightOfferDto of(FlightOffer offer) {
            var itinerary = offer.itinerary();
            var fare = offer.fare();
            return new FlightOfferDto(offer.id().toString(), itinerary.origin().value(),
                    itinerary.destination().value(), itinerary.departureDate().toString(),
                    itinerary.legs().stream().map(LegDto::of).toList(),
                    new FareDto(fare.cabin().name(), fare.checkedBags(), fare.refundable()),
                    offer.selectedOffer().provider().value(), MoneyDto.of(offer.basePrice()),
                    MoneyDto.of(offer.markup()), MoneyDto.of(offer.finalPrice()), offer.offerCount(), true);
        }
    }

    /** {@code nextCursor} is {@code null} on the last page. */
    public record SearchPageDto(List<FlightOfferDto> items, String nextCursor, boolean hasNext, boolean fromCache) {
        static SearchPageDto of(SearchPage page) {
            return new SearchPageDto(page.items().stream().map(FlightOfferDto::of).toList(), page.nextCursor(),
                    page.hasNext(), page.fromCache());
        }
    }

    public record AggregationStartDto(String origin, String destination, String departureDate) {
    }

    /**
     * One provider's answer to a job. {@code errorCode} is {@code null} when it succeeded, otherwise {@code TIMEOUT} or
     * {@code PROVIDER_ERROR}; the provider's error message is logged, never returned.
     */
    public record ProviderOutcomeDto(String provider, String status, int offers, int malformedRecords, long latencyMs,
                                     String errorCode) {
        static ProviderOutcomeDto of(ProviderOutcome o) {
            String code = switch (o.status()) {
                case SUCCEEDED -> null;
                case TIMED_OUT -> "TIMEOUT";
                case FAILED -> "PROVIDER_ERROR";
            };
            return new ProviderOutcomeDto(o.provider().value(), o.status().name(), o.offers(), o.malformedRecords(),
                    o.latency().toMillis(), code);
        }
    }

    /** {@code partial} is true when at least one provider did not answer; {@code providers} names them. */
    public record JobDto(String jobId, String status, boolean partial, String origin, String destination,
                         String departureDate, List<ProviderOutcomeDto> providers, int offersReceived,
                         String failureReason, String createdAt, String completedAt) {
        static JobDto of(AggregationJob job) {
            var r = job.request();
            return new JobDto(job.id().toString(), job.status().name(),
                    job.status() == JobStatus.PARTIAL, r.origin().value(),
                    r.destination().value(), r.departureDate().toString(),
                    job.outcomes().stream().map(ProviderOutcomeDto::of).toList(), job.offersReceived(),
                    publicReason(job.failureReason()), job.createdAt().toString(), iso(job.completedAt()));
        }
    }

    /** Payload of the {@code offer-change} SSE event. */
    public record OfferChangeDto(String changeId, String type, String offerId, String origin, String destination,
                                 String departureDate, String firstDepartureAt, MoneyDto previousPrice,
                                 MoneyDto newPrice) {
        static OfferChangeDto of(java.util.UUID changeId, OfferChange c) {
            return new OfferChangeDto(changeId.toString(), c.type().name(), c.id().toString(),
                    c.route().origin().value(), c.route().destination().value(), c.route().departureDate().toString(),
                    c.firstDepartureAt().toString(), MoneyDto.of(c.previousPrice()), MoneyDto.of(c.newPrice()));
        }
    }

    /**
     * Circuit-breaker view of one provider. {@code available} is false while the breaker is OPEN (calls fail fast);
     * rates are -1 until the breaker has recorded enough calls.
     */
    public record ProviderHealthDto(String provider, String circuitState, boolean available, float failureRate,
                                    float slowCallRate, int bufferedCalls, int failedCalls) {
    }

    /** {@code eventId} is null when the dead letter has no {@code x-event-id} header. */
    public record ReplayDto(int partition, long offset, String eventId) {
    }

    /** {@code airports} is empty when any well-formed IATA code is accepted. */
    public record AirportsDto(List<String> airports) {
    }

    /** {@code carriers} is empty when any well-formed IATA airline code is accepted. */
    public record CarriersDto(List<String> carriers) {
    }

    /** Only the use case's fixed texts are returned; anything else (an exception summary) becomes "internal error". */
    private static String publicReason(String reason) {
        if (reason == null || reason.equals(AggregationJob.NO_PROVIDER_ANSWERED) || reason.equals(AggregationJob.CAPACITY_EXHAUSTED)) {
            return reason;
        }
        return "internal error";
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
