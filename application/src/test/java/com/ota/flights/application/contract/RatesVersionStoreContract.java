package com.ota.flights.application.contract;

import com.ota.flights.application.port.out.RatesVersionStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class RatesVersionStoreContract {

    protected abstract RatesVersionStore store();

    @Test
    @DisplayName("the stored version only grows; a lower version reports the higher one")
    void monotonic() {
        assertThat(store().raiseTo(2)).isEqualTo(2);
        assertThat(store().raiseTo(5)).isEqualTo(5);
        assertThat(store().raiseTo(3)).isEqualTo(5);
        assertThat(store().raiseTo(5)).isEqualTo(5);
    }
}
