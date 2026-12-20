package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What card-service answers (contracts/card-service.provides-to.issuer-service.yaml, CardVerificationResponse).
 * Decide on {@code result} only. productType and status are for information: kept as
 * plain text, so a new value added by card-service does not break this service.
 * cardId, accountId and maskedPan are null when the card is unknown.
 *
 * @param singleUse VIRTUAL card only (0.2.1): true for a card that pays once. Null for the other cards (CFL-129)
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CardVerificationResponse(UUID transactionId, CardCheckResult result, UUID cardId,
                                       UUID accountId, String productType, String status,
                                       String maskedPan, Instant checkedAt, Boolean singleUse) {

    /** A card that is not single use. */
    @SuppressWarnings("java:S107")
    public CardVerificationResponse(UUID transactionId, CardCheckResult result, UUID cardId, UUID accountId,
                                    String productType, String status, String maskedPan, Instant checkedAt) {
        this(transactionId, result, cardId, accountId, productType, status, maskedPan, checkedAt, null);
    }

    /** A card that pays only once (CFL-129). Absent or false: any number of payments. */
    public boolean isSingleUse() {
        return Boolean.TRUE.equals(singleUse);
    }
}
