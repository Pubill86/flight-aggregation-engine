package com.ota.flights.infrastructure.web;

import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.infrastructure.messaging.DeadLetterReplayer;
import com.ota.flights.infrastructure.provider.HttpFlightProvider;
import com.ota.flights.infrastructure.web.ApiModel.ProviderHealthDto;
import com.ota.flights.infrastructure.web.ApiModel.ReplayDto;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Operational endpoints (ADR-0008). They read infrastructure state directly rather than through input ports:
 * provider circuit breakers, and the dead-letter replayer, which exists only when {@code flights.web.admin-enabled}
 * is true and the pipeline mode is {@code kafka}.
 */
@RestController
@Tag(name = "Operations")
public class OperationsController {

    private final List<FlightProviderPort> providers;
    private final Optional<DeadLetterReplayer> replayer;
    private final int deadLetterPartitions;

    @org.springframework.beans.factory.annotation.Autowired
    public OperationsController(List<FlightProviderPort> providers,
                                org.springframework.beans.factory.ObjectProvider<DeadLetterReplayer> replayers,
                                WebProperties web, com.ota.flights.infrastructure.messaging.PipelineProperties pipeline) {
        this(providers, web.adminEnabled() ? Optional.ofNullable(replayers.getIfAvailable()) : Optional.empty(),
                pipeline.partitions());
    }

    /**
     * @param replayer             empty when replay is disabled; the endpoint then answers 404
     * @param deadLetterPartitions partitions of the dead-letter topic (valid range of {@code partition})
     */
    OperationsController(List<FlightProviderPort> providers, Optional<DeadLetterReplayer> replayer,
                                int deadLetterPartitions) {
        this.providers = List.copyOf(providers);
        this.replayer = Objects.requireNonNull(replayer, "replayer");
        this.deadLetterPartitions = deadLetterPartitions;
    }

    @GetMapping("/api/v1/providers/health")
    @Operation(summary = "Circuit-breaker state of each provider on this instance")
    public List<ProviderHealthDto> health() {
        return providers.stream().filter(HttpFlightProvider.class::isInstance).map(HttpFlightProvider.class::cast)
                .map(p -> health(p.id().value(), p.circuitBreaker())).toList();
    }

    @PostMapping("/api/v1/admin/dead-letters/replay")
    @Operation(summary = "Republish one dead letter to flight.raw unchanged (disabled by default)")
    public ResponseEntity<ReplayDto> replay(@RequestBody ReplayRequest body) {
        DeadLetterReplayer active = replayer.orElseThrow(() -> new ApiExceptionHandler.NotFoundException(
                "dead-letter replay is disabled (flights.web.admin-enabled=false or in-process pipeline mode)"));
        Map<String, String> errors = new LinkedHashMap<>();
        if (body == null || body.partition() == null || body.partition() < 0 || body.partition() >= deadLetterPartitions) {
            errors.put("partition", "must be between 0 and " + (deadLetterPartitions - 1));
        }
        if (body == null || body.offset() == null || body.offset() < 0) {
            errors.put("offset", "must be zero or positive");
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        DeadLetterReplayer.Replayed replayed;
        try {
            replayed = active.replay(body.partition(), body.offset()).orElseThrow(() ->
                    new ApiExceptionHandler.NotFoundException("no dead letter at " + body.partition() + "@" + body.offset()));
        } catch (ApiExceptionHandler.NotFoundException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiExceptionHandler.UnavailableException("the dead letter could not be replayed, retry later", e);
        }
        return ResponseEntity.accepted().body(new ReplayDto(body.partition(), body.offset(), replayed.eventId()));
    }

    static ProviderHealthDto health(String provider, CircuitBreaker breaker) {
        CircuitBreaker.Metrics m = breaker.getMetrics();
        CircuitBreaker.State state = breaker.getState();
        return new ProviderHealthDto(provider, state.name(), state != CircuitBreaker.State.OPEN
                && state != CircuitBreaker.State.FORCED_OPEN, m.getFailureRate(), m.getSlowCallRate(),
                m.getNumberOfBufferedCalls(), m.getNumberOfFailedCalls());
    }

    public record ReplayRequest(Integer partition, Long offset) {
    }
}
