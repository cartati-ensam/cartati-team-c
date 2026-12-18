package com.cartati.issuer.authorization.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * POST /api/issuer/accounts/{accountId}/deposits: cash brought to the counter (CFL-156, ISS-04).
 * The agent is not in the body: it is the X-User-Id set by the gateway.
 *
 * @param amountMinor cents, at least 1
 * @param currency    the account's currency: only MAD for now (one bank, one currency)
 * @param label       shown in the client file, e.g. "Dépôt espèces"; optional
 */
public record DepositRequest(
        @NotNull @Positive Long amountMinor,
        @NotNull @Pattern(regexp = "^MAD$", message = "must be MAD") String currency,
        @Size(max = 100) String label) {
}
