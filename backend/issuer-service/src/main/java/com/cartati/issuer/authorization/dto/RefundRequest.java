package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * POST /api/issuer/refunds (CFL-110), sent by the switch.
 *
 * @param refundId      created by the merchant module of acquirer-service, unchanged end to end; the idempotency
 *                      key (a payment can have several partial refunds, so transactionId cannot be the key)
 * @param transactionId the payment given back, in full or in part
 * @param amountMinor   cents, at least 1
 * @param currency      the currency of the payment
 * @param reason        optional, from the merchant. Free text: neither stored nor logged
 * @param requestedAt   when the switch sent the request
 */
public record RefundRequest(
        @NotNull UUID refundId,
        @NotNull UUID transactionId,
        @NotNull @Positive Long amountMinor,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$", message = "must be 3 capital letters") String currency,
        @Size(max = 255) String reason,
        @NotNull Instant requestedAt) {
}
