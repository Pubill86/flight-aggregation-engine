package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.infrastructure.messaging.OfferChangedEvent;
import com.ota.flights.infrastructure.web.ApiModel.OfferChangeDto;
import org.springframework.context.event.EventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Fans read-model changes out to {@code offer-change} streams (ADR-0008). The event id is the change id: delivery
 * is at least once, so clients de-duplicate on it. Runs on the publishing thread but only queues; never throws.
 */
public class OfferChangeBroadcaster {

    static final String EVENT = "offer-change";
    private static final Logger LOG = Logger.getLogger(OfferChangeBroadcaster.class.getName());

    private final SseHub hub;

    public OfferChangeBroadcaster(SseHub hub) {
        this.hub = Objects.requireNonNull(hub, "hub");
    }

    public SseEmitter subscribe(Filter filter) {
        return hub.open(Objects.requireNonNull(filter, "filter")).emitter();
    }

    @EventListener
    public void on(OfferChangedEvent event) {
        try {
            var published = event.change();
            RouteKey route = published.change().route();
            hub.publish(topic -> topic instanceof Filter f && f.matches(route), EVENT,
                    published.changeId().toString(), OfferChangeDto.of(published.changeId(), published.change()));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "could not broadcast an offer change", e);
        }
    }

    /** Optional route filter of one stream; a missing part matches everything. */
    public record Filter(AirportCode origin, AirportCode destination, LocalDate departureDate) {

        /** @throws InvalidRequestException if a code is not a valid airport code */
        static Filter parse(String origin, String destination, LocalDate departureDate) {
            Map<String, String> errors = new LinkedHashMap<>();
            AirportCode o = Codes.airport("origin", origin, errors);
            AirportCode d = Codes.airport("destination", destination, errors);
            if (!errors.isEmpty()) {
                throw new InvalidRequestException(errors);
            }
            return new Filter(o, d, departureDate);
        }

        boolean matches(RouteKey route) {
            return (origin == null || origin.equals(route.origin()))
                    && (destination == null || destination.equals(route.destination()))
                    && (departureDate == null || departureDate.equals(route.departureDate()));
        }
    }
}
