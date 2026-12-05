package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** HTTP adapter wiring (ADR-0008): SSE streams and their timers, CORS for the dashboard, OpenAPI metadata. */
@Configuration(proxyBeanMethods = false)
public class WebConfiguration implements WebMvcConfigurer {

    private final WebProperties properties;

    public WebConfiguration(WebProperties properties) {
        this.properties = properties;
    }

    @Bean
    SseHub sseHub(ObjectProvider<MeterRegistry> registry) {
        SseHub hub = new SseHub(properties);
        registry.ifAvailable(r -> Gauge.builder("flights.sse.streams", hub, SseHub::openStreams)
                .description("Open server-sent event streams on this instance").register(r));
        return hub;
    }

    @Bean
    JobEventStreams jobEventStreams(SseHub hub, AggregateFlightsUseCase aggregation) {
        return new JobEventStreams(hub, aggregation);
    }

    @Bean
    OfferChangeBroadcaster offerChangeBroadcaster(SseHub hub) {
        return new OfferChangeBroadcaster(hub);
    }

    /**
     * Heartbeats and job re-reads, one thread each, so a slow job read never delays heartbeats. A tick only
     * queues events and reads jobs.
     */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService sseTimers(SseHub hub, JobEventStreams jobs) {
        ScheduledExecutorService timers = Executors.newScheduledThreadPool(2,
                Thread.ofPlatform().name("sse-timers-", 0).daemon().factory());
        long heartbeat = properties.heartbeat().toMillis();
        long poll = properties.jobPollInterval().toMillis();
        timers.scheduleWithFixedDelay(guarded(hub::heartbeat), heartbeat, heartbeat, TimeUnit.MILLISECONDS);
        timers.scheduleWithFixedDelay(guarded(jobs::pollOpenJobs), poll, poll, TimeUnit.MILLISECONDS);
        return timers;
    }

    @Bean
    OpenAPI flightsOpenApi() {
        return new OpenAPI().info(new Info().title("Flight Aggregation API").version("v1")
                .description("Search aggregated flight offers, run provider aggregation jobs and follow live updates "
                        + "(ADR-0008). Errors are RFC 9457 problem details."));
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (!properties.allowedOrigins().isEmpty()) {
            registry.addMapping("/api/**").allowedOrigins(properties.allowedOrigins().toArray(String[]::new))
                    .allowedMethods("GET", "POST", "OPTIONS").exposedHeaders("Location", "Retry-After");
        }
    }

    /** A failing tick must not cancel the periodic task. */
    private static Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                java.util.logging.Logger.getLogger(WebConfiguration.class.getName())
                        .log(java.util.logging.Level.WARNING, "SSE timer task failed", e);
            }
        };
    }
}
