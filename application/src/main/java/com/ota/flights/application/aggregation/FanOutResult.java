package com.ota.flights.application.aggregation;

import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.ProviderId;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * @param outcomes  one per provider, in configuration order
 * @param responses parsed answers of the providers that succeeded
 */
public record FanOutResult(List<ProviderOutcome> outcomes, Map<ProviderId, ProviderResponse> responses) {

    public FanOutResult {
        outcomes = List.copyOf(Objects.requireNonNull(outcomes, "outcomes"));
        responses = Map.copyOf(Objects.requireNonNull(responses, "responses"));
    }

    public ProviderOutcome outcome(ProviderId provider) {
        return outcomes.stream().filter(o -> o.provider().equals(provider)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no outcome for " + provider));
    }
}
