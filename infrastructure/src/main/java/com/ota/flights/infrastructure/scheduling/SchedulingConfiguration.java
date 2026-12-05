package com.ota.flights.infrastructure.scheduling;

import com.ota.flights.infrastructure.messaging.OutboxRelay;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Background work; {@code flights.scheduling.enabled=false} turns it off (tests drive it directly). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "flights.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration {

    private final OutboxRelay relay;
    private final MaintenanceRunner maintenance;

    SchedulingConfiguration(OutboxRelay relay, MaintenanceRunner maintenance) {
        this.relay = relay;
        this.maintenance = maintenance;
    }

    @Scheduled(fixedDelayString = "${flights.scheduling.relay-interval:500ms}")
    void relayOutbox() {
        relay.relay();
    }

    @Scheduled(initialDelayString = "${flights.scheduling.maintenance-initial-delay:10s}",
            fixedDelayString = "${flights.scheduling.maintenance-interval:60s}")
    void maintain() {
        maintenance.runOnce();
    }
}
