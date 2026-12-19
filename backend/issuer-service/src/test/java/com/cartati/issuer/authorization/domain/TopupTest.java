package com.cartati.issuer.authorization.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.cartati.common.money.Money;

/** A top-up row (CFL-121), without database. */
class TopupTest {

    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");

    @Test
    void a_recorded_top_up_is_new_until_it_is_stored() {
        Topup topup = topup(Money.mad(100));

        // new: save() inserts it, so a duplicate key fails instead of merging into the first top-up
        assertThat(topup.isNew()).isTrue();
        topup.markStored();
        assertThat(topup.isNew()).isFalse();
    }

    @Test
    void a_top_up_must_be_positive() {
        assertThatThrownBy(() -> topup(Money.mad(0))).isInstanceOf(IllegalArgumentException.class);
    }

    private static Topup topup(Money amount) {
        return Topup.record(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), amount, NOW);
    }
}
