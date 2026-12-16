package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.CardCheckResult;

/** The table of contracts/issuer-card.yaml: every card-service result gets the right common refusal code. */
class CardCheckMapperTest {

    @Test
    void ok_lets_the_payment_go_on() {
        assertThat(CardCheckMapper.refusalFor(CardCheckResult.OK)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "UNKNOWN_CARD,            CARTE_INCONNUE",
            "BLOCKED,                 CARTE_BLOQUEE",
            "OPPOSED,                 CARTE_BLOQUEE",
            "CLOSED,                  CARTE_BLOQUEE",
            "VIRTUAL_WRONG_MERCHANT,  CARTE_BLOQUEE",
            "EXPIRED,                 CARTE_EXPIREE",
            "EXPIRY_MISMATCH,         CARTE_EXPIREE",
            "VIRTUAL_EXPIRED,         CARTE_EXPIREE",
            "VIRTUAL_ALREADY_USED,    CARTE_EXPIREE",
            "CVV_MISMATCH,            CVV_INVALIDE",
            "VIRTUAL_AMOUNT_EXCEEDED, PLAFOND_DEPASSE"
    })
    void each_refused_result_gets_its_common_code(CardCheckResult result, RefusalCode expected) {
        assertThat(CardCheckMapper.refusalFor(result)).contains(expected);
    }

    @ParameterizedTest
    @EnumSource(value = CardCheckResult.class, names = "OK", mode = EnumSource.Mode.EXCLUDE)
    void a_blocked_card_or_any_other_failure_is_never_accepted(CardCheckResult result) {
        assertThat(CardCheckMapper.refusalFor(result)).isPresent();
    }

    @ParameterizedTest
    @EnumSource(CardCheckResult.class)
    void the_issuer_never_answers_a_code_reserved_to_the_switch(CardCheckResult result) {
        assertThat(CardCheckMapper.refusalFor(result)).isNotEqualTo(Optional.of(RefusalCode.SUSPICION_FRAUDE));
    }
}
