package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.issuer.authorization.domain.AccountClosure;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The closing of a prepaid account (CFL-123): the same answer for the first call and every later one.
 *
 * @param paidOutMinor    the whole balance at the closing, in cents; 0 for an empty card
 * @param targetAccountId only for TRANSFER
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CloseAccountResponse(UUID accountId, long paidOutMinor, AccountClosure.Payout payout,
                                   UUID targetAccountId, Instant closedAt) {

    public static CloseAccountResponse of(AccountClosure closure) {
        return new CloseAccountResponse(closure.getAccountId(), closure.paidOut().amountMinor(),
                closure.getPayout(), closure.getTargetAccountId(), closure.getClosedAt());
    }
}
