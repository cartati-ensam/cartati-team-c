package com.cartati.issuer.authorization.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * POST /api/issuer/prepaid/{cardId}/topup (CFL-121, ISS-03).
 *
 * @param sourceAccountId the caller's current account, debited
 * @param amountMinor     cents, at least 1
 * @param currency        the currency of both accounts: only MAD for now (one bank, one currency)
 */
public record TopUpRequest(
        @NotNull UUID sourceAccountId,
        @NotNull @Positive Long amountMinor,
        @NotNull @Pattern(regexp = "^MAD$", message = "must be MAD") String currency) {
}
