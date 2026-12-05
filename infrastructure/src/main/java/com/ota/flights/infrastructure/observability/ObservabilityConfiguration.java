package com.ota.flights.infrastructure.observability;

import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.infrastructure.events.AggregationJobUpdatedEvent;
import com.ota.flights.infrastructure.provider.HttpFlightProvider;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;

import java.util.List;
import java.util.Locale;

/**
 * Metrics and log correlation (spec §14). HTTP server, WebClient, JVM, HikariCP and Kafka client metrics come from
 * Spring Boot; this adds the business metrics, the providers' resilience state and the correlation-id filter.
 */
@Configuration(proxyBeanMethods = false)
public class ObservabilityConfiguration {

    @Bean
    FlightsMetrics flightsMetrics(MeterRegistry registry) {
        return new FlightsMetrics(registry);
    }

    /** Circuit-breaker state and call rates, bulkhead saturation and retries per provider. */
    @Bean
    MeterBinder providerResilienceMetrics(List<FlightProviderPort> providers) {
        List<HttpFlightProvider> http = providers.stream()
                .filter(HttpFlightProvider.class::isInstance).map(HttpFlightProvider.class::cast).toList();
        return registry -> {
            for (HttpFlightProvider provider : http) {
                String id = provider.id().value();
                CircuitBreaker breaker = provider.circuitBreaker();
                for (CircuitBreaker.State state : List.of(CircuitBreaker.State.CLOSED, CircuitBreaker.State.OPEN,
                        CircuitBreaker.State.HALF_OPEN)) {
                    Gauge.builder("flights.provider.circuit.state", breaker, b -> b.getState() == state ? 1 : 0)
                            .description("1 for the current circuit-breaker state of the provider, else 0")
                            .tags("provider", id, "state", state.name().toLowerCase(Locale.ROOT)).register(registry);
                }
                Gauge.builder("flights.provider.circuit.failure.rate", breaker, b -> b.getMetrics().getFailureRate())
                        .description("Failure rate in percent over the sliding window; -1 until enough calls")
                        .tag("provider", id).register(registry);
                Gauge.builder("flights.provider.bulkhead.available", provider.bulkhead(),
                                b -> b.getMetrics().getAvailableConcurrentCalls())
                        .description("Free concurrent-call permits of the provider").tag("provider", id).register(registry);
                FunctionCounter.builder("flights.provider.retries", provider, HttpFlightProvider::retryCount)
                        .description("Provider call attempts after the first").tag("provider", id)
                        .register(registry);
            }
        };
    }

    @Bean
    FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
        var registration = new FilterRegistrationBean<>(new CorrelationIdFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    JobMetricsListener jobMetricsListener(FlightsMetrics metrics) {
        return new JobMetricsListener(metrics);
    }

    /** Records each job of this instance when it reaches its final status. */
    public static final class JobMetricsListener {

        private final FlightsMetrics metrics;

        JobMetricsListener(FlightsMetrics metrics) {
            this.metrics = metrics;
        }

        @EventListener
        public void on(AggregationJobUpdatedEvent event) {
            metrics.jobUpdated(event.job());
        }
    }
}
