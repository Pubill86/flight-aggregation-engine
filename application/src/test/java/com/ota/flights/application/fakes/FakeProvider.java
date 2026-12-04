package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.FlightProviderPort;
import com.ota.flights.application.port.out.ProviderQuery;
import com.ota.flights.application.port.out.ProviderResponse;
import com.ota.flights.domain.model.ProviderId;
import com.ota.flights.domain.model.ProviderOffer;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Scriptable provider: answers, fails, throws synchronously, or never answers. */
public final class FakeProvider implements FlightProviderPort {

    private final ProviderId id;
    private final Function<ProviderQuery, CompletableFuture<ProviderResponse>> behaviour;
    public CompletableFuture<ProviderResponse> lastFuture;
    public int calls;

    private FakeProvider(ProviderId id, Function<ProviderQuery, CompletableFuture<ProviderResponse>> behaviour) {
        this.id = id;
        this.behaviour = behaviour;
    }

    public static FakeProvider answering(ProviderId id, List<ProviderOffer> offers) {
        return answering(id, offers, 0);
    }

    public static FakeProvider answering(ProviderId id, List<ProviderOffer> offers, int malformed) {
        return new FakeProvider(id, q -> CompletableFuture.completedFuture(new ProviderResponse(offers, malformed)));
    }

    public static FakeProvider failing(ProviderId id, String message) {
        return new FakeProvider(id, q -> CompletableFuture.failedFuture(new IllegalStateException(message)));
    }

    public static FakeProvider throwingSynchronously(ProviderId id) {
        return new FakeProvider(id, q -> {
            throw new IllegalStateException("bug in adapter");
        });
    }

    public static FakeProvider hanging(ProviderId id) {
        return new FakeProvider(id, q -> new CompletableFuture<>());
    }

    @Override
    public ProviderId id() {
        return id;
    }

    @Override
    public CompletableFuture<ProviderResponse> search(ProviderQuery query) {
        calls++;
        lastFuture = behaviour.apply(query);
        return lastFuture;
    }
}
