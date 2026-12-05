package com.ota.flights.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Map;

/**
 * Business settings of the engine.
 *
 * @param sellingCurrency currency of every final price (ADR-0003)
 * @param markupRate      OTA markup on the converted base price
 * @param ratesVersion    version of {@code ratesToSelling}; raise it with every rates change (ADR-0005 rev 3, issue 3)
 * @param ratesToSelling  one unit of each provider currency in the selling currency
 * @param quoteMaxAge     quotes not confirmed for longer are expired; older batches are STALE
 * @param cursorSecret    HMAC key of search cursors, at least 32 bytes (never use the local profile's in production)
 * @param searchCacheTtl  lifetime of a cached search page
 * @param aggregationThreads   threads running aggregation jobs
 * @param aggregationQueue     jobs waiting for a thread; beyond it new jobs fail at once ("capacity exhausted")
 * @param airports             IATA codes accepted as origin or destination; empty accepts any code
 * @param carriers             IATA airline codes accepted as the search carrier filter; empty accepts any code
 */
@ConfigurationProperties("flights")
public record FlightsProperties(Currency sellingCurrency, BigDecimal markupRate, Long ratesVersion,
                                Map<Currency, BigDecimal> ratesToSelling, Duration quoteMaxAge, String cursorSecret,
                                Duration searchCacheTtl, Integer aggregationThreads, Integer aggregationQueue,
                                List<String> airports, List<String> carriers) {

    public FlightsProperties {
        sellingCurrency = sellingCurrency == null ? Currency.getInstance("EUR") : sellingCurrency;
        markupRate = markupRate == null ? new BigDecimal("0.05") : markupRate;
        ratesVersion = ratesVersion == null ? 1L : ratesVersion;
        ratesToSelling = ratesToSelling == null ? Map.of() : Map.copyOf(ratesToSelling);
        quoteMaxAge = quoteMaxAge == null ? Duration.ofHours(6) : quoteMaxAge;
        searchCacheTtl = searchCacheTtl == null ? Duration.ofSeconds(60) : searchCacheTtl;
        aggregationThreads = aggregationThreads == null ? 8 : aggregationThreads;
        aggregationQueue = aggregationQueue == null ? 100 : aggregationQueue;
        airports = airports == null ? List.of() : List.copyOf(airports);
        carriers = carriers == null ? List.of() : List.copyOf(carriers);
        if (cursorSecret == null || cursorSecret.isBlank()) {
            throw new IllegalArgumentException("flights.cursor-secret is required (CURSOR_SECRET, at least 32 bytes)");
        }
    }
}
