package com.ota.flights.infrastructure.events;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.port.out.AggregationJobNotifier;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Objects;

/** Job transitions as in-process events ({@link AggregationJobUpdatedEvent}), which feed the job SSE streams (ADR-0008). */
public class ApplicationEventJobNotifier implements AggregationJobNotifier {

    private final ApplicationEventPublisher events;

    public ApplicationEventJobNotifier(ApplicationEventPublisher events) {
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public void jobUpdated(AggregationJob job) {
        events.publishEvent(new AggregationJobUpdatedEvent(job));
    }
}
