package com.cartati.card.service;

import java.time.Instant;
import java.util.UUID;

/**
 * What card-service asks issuer-service about accounts (contract issuer-service.provides-to.card-service).
 * An interface so the tests can replace issuer-service.
 */
public interface IssuerAccounts {

    /**
     * Closes a PREPAID account and pays out its balance, in one transaction at the issuer. Idempotent: an account
     * already closed gives the first answer again.
     *
     * @param targetAccountId current account that receives the balance; null = paid out in cash at the counter
     * @throws com.cartati.card.exception.PrepaidClosureRefusedException when the issuer refuses or does not answer
     */
    Payout closeAccount(UUID accountId, UUID cardId, UUID targetAccountId);

    /** CloseAccountResponse of the contract. */
    record Payout(UUID accountId, long paidOutMinor, String payout, UUID targetAccountId, Instant closedAt) {
    }
}
