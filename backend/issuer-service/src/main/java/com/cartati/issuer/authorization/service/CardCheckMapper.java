package com.cartati.issuer.authorization.service;

import java.util.Optional;

import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.CardCheckResult;

/**
 * From card-service's result to the refusal code sent to the switch.
 * The table of contracts/issuer-card.yaml ("FROM result TO THE REFUSAL CODE").
 *
 * The switch has no "default" on purpose: a new CardCheckResult value does not compile
 * until it is given its refusal code here, so no case can be forgotten.
 */
public final class CardCheckMapper {

    private CardCheckMapper() {
    }

    /** Empty for OK (the payment goes on), else the refusal code. */
    public static Optional<RefusalCode> refusalFor(CardCheckResult result) {
        RefusalCode code = switch (result) {
            case OK -> null;
            case UNKNOWN_CARD -> RefusalCode.CARTE_INCONNUE;
            case BLOCKED, OPPOSED, CLOSED, VIRTUAL_WRONG_MERCHANT -> RefusalCode.CARTE_BLOQUEE;
            case EXPIRED, EXPIRY_MISMATCH, VIRTUAL_EXPIRED, VIRTUAL_ALREADY_USED -> RefusalCode.CARTE_EXPIREE;
            case CVV_MISMATCH -> RefusalCode.CVV_INVALIDE;
            case VIRTUAL_AMOUNT_EXCEEDED -> RefusalCode.PLAFOND_DEPASSE;
        };
        return Optional.ofNullable(code);
    }
}
