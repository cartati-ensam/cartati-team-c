package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardCheckResult;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The answer to a card check (contracts/issuer-card.yaml, CardVerificationResponse).
 * Ids and a result only: never the PAN, the CVV or the expiry.
 * For an unknown card, only transactionId, result and checkedAt are sent.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CardVerificationResponse(UUID transactionId, CardCheckResult result, UUID cardId, UUID accountId,
                                       ProductType productType, CardStatus status, String maskedPan,
                                       Instant checkedAt) {

    public static CardVerificationResponse unknown(UUID transactionId, Instant checkedAt) {
        return new CardVerificationResponse(transactionId, CardCheckResult.UNKNOWN_CARD,
                null, null, null, null, null, checkedAt);
    }

    public static CardVerificationResponse of(UUID transactionId, CardCheckResult result, Card card,
                                              Instant checkedAt) {
        return new CardVerificationResponse(transactionId, result, card.getId(), card.getAccountId(),
                card.getProductType(), card.getStatus(), card.getPanMasked(), checkedAt);
    }
}
