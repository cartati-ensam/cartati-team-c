package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.Topup;

/**
 * A top-up done (CFL-121). Amounts in cents.
 *
 * @param topupId              the Idempotency-Key, also operationId of card.operation.recorded
 * @param prepaidBalanceMinor  the balance of the prepaid account
 * @param sourceAvailableMinor what can still be spent on the source account (balance − hold)
 */
public record TopUpResponse(
        UUID topupId,
        UUID cardId,
        long amountMinor,
        long prepaidBalanceMinor,
        long sourceAvailableMinor,
        Instant createdAt) {

    public static TopUpResponse of(Topup topup, Account prepaid, Account source) {
        return new TopUpResponse(topup.getId(), topup.getCardId(), topup.amount().amountMinor(),
                prepaid.balance().amountMinor(), source.available().amountMinor(), topup.getCreatedAt());
    }
}
