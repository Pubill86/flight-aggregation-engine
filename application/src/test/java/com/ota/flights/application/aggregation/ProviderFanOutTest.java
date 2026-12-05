package com.ota.flights.application.aggregation;

import com.ota.flights.application.fakes.FakeProvider;
import com.ota.flights.application.fakes.ManualTime;
import com.ota.flights.application.job.ProviderOutcome;
import com.ota.flights.application.port.out.ProviderQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.ota.flights.application.Fixtures.ALPHA;
import static com.ota.flights.application.Fixtures.BETA;
import static com.ota.flights.application.Fixtures.DAY;
import static com.ota.flights.application.Fixtures.GAMMA;
import static com.ota.flights.application.Fixtures.airport;
import static com.ota.flights.application.Fixtures.eur;
import static com.ota.flights.application.Fixtures.madBcn;
import static com.ota.flights.application.Fixtures.offer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ProviderFanOut: concurrent calls, overall deadline, partial results")
class ProviderFanOutTest {

    private static final ProviderQuery QUERY = new ProviderQuery(airport("MAD"), airport("BCN"), DAY);
    private static final Duration DEADLINE = Duration.ofMillis(300);

    @Test
    @DisplayName("all providers answer: every outcome SUCCEEDED with offer and malformed counts")
    void allSucceed() {
        var fanOut = new ProviderFanOut(List.of(
                FakeProvider.answering(ALPHA, List.of(offer(ALPHA, "A1", madBcn(), eur("10")))),
                FakeProvider.answering(BETA, List.of(), 2),
                FakeProvider.answering(GAMMA, List.of(offer(GAMMA, "G1", madBcn(), eur("11")), offer(GAMMA, "G2", madBcn(), eur("12"))))),
                DEADLINE);

        FanOutResult result = fanOut.fetch(QUERY);

        assertThat(result.outcomes()).extracting(ProviderOutcome::provider).containsExactly(ALPHA, BETA, GAMMA);
        assertThat(result.outcomes()).allMatch(ProviderOutcome::succeeded);
        assertThat(result.outcomes()).extracting(ProviderOutcome::offers).containsExactly(1, 0, 2);
        assertThat(result.outcomes().get(1).malformedRecords()).isEqualTo(2);
        assertThat(result.responses()).containsOnlyKeys(ALPHA, BETA, GAMMA);
    }

    @Test
    @DisplayName("a provider failing (e.g. HTTP 500 after retries) does not affect the others")
    void oneFails() {
        var fanOut = new ProviderFanOut(List.of(
                FakeProvider.answering(ALPHA, List.of(offer(ALPHA, "A1", madBcn(), eur("10")))),
                FakeProvider.failing(BETA, "HTTP 500"),
                FakeProvider.answering(GAMMA, List.of())), DEADLINE);

        FanOutResult result = fanOut.fetch(QUERY);

        assertThat(result.outcome(BETA).status()).isEqualTo(ProviderOutcome.Status.FAILED);
        assertThat(result.outcome(BETA).error()).contains("HTTP 500");
        assertThat(result.outcome(ALPHA).succeeded()).isTrue();
        assertThat(result.responses()).containsOnlyKeys(ALPHA, GAMMA);
    }

    @Test
    @DisplayName("an adapter throwing synchronously is contained as FAILED")
    void synchronousThrow() {
        var fanOut = new ProviderFanOut(List.of(FakeProvider.throwingSynchronously(ALPHA),
                FakeProvider.answering(BETA, List.of())), DEADLINE);

        FanOutResult result = fanOut.fetch(QUERY);

        assertThat(result.outcome(ALPHA).status()).isEqualTo(ProviderOutcome.Status.FAILED);
        assertThat(result.outcome(BETA).succeeded()).isTrue();
    }

    @Test
    @DisplayName("a provider that never answers is TIMED_OUT exactly at the deadline, its call is cancelled, others are kept")
    void deadline() {
        FakeProvider slow = FakeProvider.hanging(GAMMA);
        var time = new ManualTime();
        var fanOut = new ProviderFanOut(List.of(
                FakeProvider.answering(ALPHA, List.of(offer(ALPHA, "A1", madBcn(), eur("10")))), slow), DEADLINE, time, time);

        FanOutResult result = fanOut.fetch(QUERY);

        assertThat(result.outcome(GAMMA).status()).isEqualTo(ProviderOutcome.Status.TIMED_OUT);
        assertThat(result.outcome(GAMMA).latency()).isEqualTo(DEADLINE);
        assertThat(result.outcome(ALPHA).latency()).isZero();
        assertThat(slow.lastFuture).isCancelled();
        assertThat(result.outcome(ALPHA).succeeded()).isTrue();
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.SECONDS)
    @DisplayName("with the system timer, a provider that never answers is cut off at the real deadline")
    void systemTimer() {
        FakeProvider slow = FakeProvider.hanging(GAMMA);
        FanOutResult result = new ProviderFanOut(List.of(slow), Duration.ofMillis(50)).fetch(QUERY);
        assertThat(result.outcome(GAMMA).status()).isEqualTo(ProviderOutcome.Status.TIMED_OUT);
        assertThat(result.outcome(GAMMA).latency()).isGreaterThanOrEqualTo(Duration.ofMillis(50));
        assertThat(slow.lastFuture).isCancelled();
    }

    @Test
    @DisplayName("every provider is called exactly once per fetch (no hidden retries at this level)")
    void calledOnce() {
        FakeProvider a = FakeProvider.answering(ALPHA, List.of());
        FakeProvider b = FakeProvider.failing(BETA, "boom");
        new ProviderFanOut(List.of(a, b), DEADLINE).fetch(QUERY);
        assertThat(a.calls).isEqualTo(1);
        assertThat(b.calls).isEqualTo(1);
    }

    @Test
    @DisplayName("rejects an empty provider list, duplicate provider ids and a non-positive deadline")
    void invariants() {
        assertThatThrownBy(() -> new ProviderFanOut(List.of(), DEADLINE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderFanOut(List.of(FakeProvider.answering(ALPHA, List.of()),
                FakeProvider.answering(ALPHA, List.of())), DEADLINE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderFanOut(List.of(FakeProvider.answering(ALPHA, List.of())), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
