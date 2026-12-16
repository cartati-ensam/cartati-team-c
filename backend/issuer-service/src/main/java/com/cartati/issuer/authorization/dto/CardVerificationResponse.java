package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What card-service answers (contracts/issuer-card.yaml, CardVerificationResponse).
 * Decide on {@code result} only. productType and status are for information: kept as
 * plain text, so a new value added by card-service does not break this service.
 * cardId, accountId and maskedPan are null when the card is unknown.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CardVerificationResponse(UUID transactionId, CardCheckResult result, UUID cardId,
                                       UUID accountId, String productType, String status,
                                       String maskedPan, Instant checkedAt) {
}
