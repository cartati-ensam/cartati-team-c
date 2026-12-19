package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * Create a temporary virtual card from one of the holder's cards (CFL-126).
 * The holder and the account come from the parent card: the client cannot choose them.
 *
 * @param parentCardId   the real card it is generated from (same holder, same account)
 * @param singleUse      true: one payment only (CFL-128 marks it used)
 * @param validityHours  1 to cartati.card.virtual.max-validity-hours; closed automatically after that
 * @param maxAmountMinor maximum amount of a payment, in cents; at most the parent card's daily limit
 * @param merchantId     optional: usable at this merchant only (the merchantId the switch sends)
 */
public record CreateVirtualCardRequest(
        @NotNull UUID parentCardId,
        @NotNull Boolean singleUse,
        @NotNull @Min(1) Integer validityHours,
        @NotNull @Positive Long maxAmountMinor,
        @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "1 to 64 letters, digits, - or _") String merchantId) {
}
