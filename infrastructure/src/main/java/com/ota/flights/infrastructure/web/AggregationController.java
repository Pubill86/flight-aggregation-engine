package com.ota.flights.infrastructure.web;

import com.ota.flights.application.job.AggregationJob;
import com.ota.flights.application.port.in.AggregateFlightsUseCase;
import com.ota.flights.application.port.in.AggregationRequest;
import com.ota.flights.application.port.in.InvalidRequestException;
import com.ota.flights.domain.model.AirportCode;
import com.ota.flights.infrastructure.web.ApiModel.AggregationStartDto;
import com.ota.flights.infrastructure.web.ApiModel.JobDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Asynchronous aggregation jobs: start, status and the {@code job} event stream (ADR-0008). */
@RestController
@RequestMapping("/api/v1/aggregation")
@Tag(name = "Aggregation")
public class AggregationController {

    static final String RETRY_AFTER_SECONDS = "5";

    private final AggregateFlightsUseCase aggregation;
    private final JobEventStreams streams;

    public AggregationController(AggregateFlightsUseCase aggregation, JobEventStreams streams) {
        this.aggregation = Objects.requireNonNull(aggregation, "aggregation");
        this.streams = Objects.requireNonNull(streams, "streams");
    }

    @PostMapping("/search")
    @Operation(summary = "Start a job that queries every provider for one route and date")
    public ResponseEntity<?> start(@RequestBody AggregationStartDto body) {
        AggregationJob job = aggregation.start(request(body));
        if (job.rejectedForCapacity()) {
            ProblemDetail problem = ApiExceptionHandler.problem(HttpStatus.SERVICE_UNAVAILABLE, "capacity-exhausted",
                    "Aggregation capacity exhausted", "Too many jobs are running; retry later.");
            problem.setProperty("jobId", job.id().toString());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", RETRY_AFTER_SECONDS)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
        }
        return ResponseEntity.accepted().location(URI.create("/api/v1/aggregation/" + job.id())).body(JobDto.of(job));
    }

    @GetMapping("/{jobId}")
    @Operation(summary = "Current state of a job, with each provider's outcome")
    public JobDto status(@PathVariable String jobId) {
        var id = FlightsController.uuid("jobId", jobId);
        return aggregation.status(id).map(JobDto::of)
                .orElseThrow(() -> new ApiExceptionHandler.NotFoundException("no job " + id));
    }

    @GetMapping(path = "/{jobId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Job state changes (SSE event job) until the job reaches a final state")
    public ResponseEntity<SseEmitter> events(@PathVariable String jobId) {
        return SseResponses.of(streams.subscribe(FlightsController.uuid("jobId", jobId)));
    }

    private static AggregationRequest request(AggregationStartDto body) {
        if (body == null) {
            throw new InvalidRequestException(Map.of("body", "missing or malformed JSON"));
        }
        Map<String, String> errors = new LinkedHashMap<>();
        AirportCode origin = required("origin", body.origin(), errors);
        AirportCode destination = required("destination", body.destination(), errors);
        LocalDate date = null;
        if (body.departureDate() == null || body.departureDate().isBlank()) {
            errors.put("departureDate", "is required");
        } else {
            try {
                date = LocalDate.parse(body.departureDate().trim());
            } catch (DateTimeParseException e) {
                errors.put("departureDate", "must be an ISO date (yyyy-MM-dd)");
            }
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return new AggregationRequest(origin, destination, date);
    }

    private static AirportCode required(String field, String text, Map<String, String> errors) {
        if (text == null || text.isBlank()) {
            errors.put(field, "is required");
            return null;
        }
        return Codes.airport(field, text, errors);
    }
}
