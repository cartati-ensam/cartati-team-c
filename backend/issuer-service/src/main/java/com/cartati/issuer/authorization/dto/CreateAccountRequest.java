package com.cartati.issuer.authorization.dto;

import java.util.UUID;

import com.cartati.issuer.authorization.domain.AccountType;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * POST /api/issuer/accounts: an agent opens an account for a cardholder (CFL-75).
 * The agent is not in the body: it is the X-User-Id set by the gateway, which cannot be faked by the caller.
 *
 * @param ownerUserId the cardholder (users.id, the same as card_holders.user_id in card-service)
 * @param type        CHECKING (current account) or PREPAID
 * @param currency    MAD when absent; only MAD for now (one bank, one currency)
 */
public record CreateAccountRequest(
        @NotNull UUID ownerUserId,
        @NotNull AccountType type,
        @Pattern(regexp = "^MAD$", message = "must be MAD") String currency) {

    public static final String DEFAULT_CURRENCY = "MAD";

    /** The currency asked, or MAD. */
    public String currencyOrDefault() {
        return currency == null ? DEFAULT_CURRENCY : currency;
    }
}
