package com.cartati.card.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AmountsTest {

    @Test
    void writes_cents_as_MAD() {
        assertThat(Amounts.mad(0)).isEqualTo("0,00 MAD");
        assertThat(Amounts.mad(5)).isEqualTo("0,05 MAD");
        assertThat(Amounts.mad(10_000)).isEqualTo("100,00 MAD");
        assertThat(Amounts.mad(5_000_000)).isEqualTo("50 000,00 MAD");
        assertThat(Amounts.mad(123_456_789)).isEqualTo("1 234 567,89 MAD");
    }

    @Test
    void the_limits_message_shows_MAD_not_cents() {
        assertThat(InvalidLimitsException.outOfBounds("journalier", 10_000, 5_000_000))
                .hasMessage("Plafond journalier hors bornes : entre 100,00 MAD et 50 000,00 MAD");
    }
}
