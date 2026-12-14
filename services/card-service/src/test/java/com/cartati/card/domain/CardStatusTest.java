package com.cartati.card.domain;

import static com.cartati.card.domain.CardStatus.ACTIVE;
import static com.cartati.card.domain.CardStatus.BLOCKED;
import static com.cartati.card.domain.CardStatus.CLOSED;
import static com.cartati.card.domain.CardStatus.OPPOSED;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The allowed status changes (CFL-72). */
class CardStatusTest {

    @Test
    void an_active_card_can_be_blocked_or_opposed() {
        assertThat(ACTIVE.canMoveTo(BLOCKED)).isTrue();
        assertThat(ACTIVE.canMoveTo(OPPOSED)).isTrue();
        assertThat(ACTIVE.canMoveTo(CLOSED)).isFalse();
    }

    @Test
    void a_blocked_card_can_be_unblocked_or_opposed() {
        assertThat(BLOCKED.canMoveTo(ACTIVE)).isTrue();
        assertThat(BLOCKED.canMoveTo(OPPOSED)).isTrue();
        assertThat(BLOCKED.canMoveTo(CLOSED)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(CardStatus.class)
    void opposition_and_closing_are_final(CardStatus target) {
        assertThat(OPPOSED.canMoveTo(target)).isFalse();
        assertThat(CLOSED.canMoveTo(target)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(CardStatus.class)
    void staying_on_the_same_status_is_not_a_move(CardStatus status) {
        assertThat(status.canMoveTo(status)).isFalse();
    }
}
