package com.ota.flights.application.fakes;

import com.ota.flights.application.port.out.ProviderSnapshotRepository;
import com.ota.flights.application.port.out.RouteKey;
import com.ota.flights.domain.model.ProviderId;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

public final class InMemoryProviderSnapshots implements ProviderSnapshotRepository {

    public final Map<String, Instant> marks = new HashMap<>();

    @Override
    public boolean advance(ProviderId provider, RouteKey route, Instant fetchedAt) {
        String key = provider.value() + '|' + route.asKey();
        Instant current = marks.get(key);
        if (current != null && fetchedAt.isBefore(current)) {
            return false;
        }
        marks.put(key, fetchedAt);
        return true;
    }

    @Override
    public int deleteRoutesBefore(java.time.LocalDate date, int limit) {
        var doomed = marks.keySet().stream()
                .filter(k -> java.time.LocalDate.parse(k.substring(k.length() - 10)).isBefore(date)).limit(limit).toList();
        doomed.forEach(marks::remove);
        return doomed.size();
    }
}
