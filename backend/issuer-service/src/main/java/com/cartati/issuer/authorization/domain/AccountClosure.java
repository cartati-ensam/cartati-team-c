package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import com.cartati.common.money.Money;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * A prepaid account closed, and what was paid out (table account_closures, CFL-123). Written once, never changed:
 * a second call to close the same account finds this row and answers it again.
 *
 * <p>Persistable: the id (the account) is chosen by the app, so a second insert fails instead of being merged.
 */
@Entity
@Table(name = "account_closures")
public class AccountClosure implements Persistable<UUID> {

    /** How the balance left the bank. */
    public enum Payout {
        /** to a current account of the same holder */
        TRANSFER,
        /** in cash at the counter */
        CASH
    }

    @Id
    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;

    @Enumerated(EnumType.STRING)
    @Column(name = "payout", nullable = false, updatable = false)
    private Payout payout;

    @Column(name = "paid_out_cents", nullable = false, updatable = false)
    private long paidOutCents;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "target_account_id", updatable = false)
    private UUID targetAccountId;    // null for CASH

    @Column(name = "closed_at", nullable = false, updatable = false)
    private Instant closedAt;

    @Transient
    private boolean stored;

    protected AccountClosure() {
        // for JPA
    }

    /** @param targetAccountId null: paid out in cash */
    public static AccountClosure record(UUID accountId, UUID cardId, Money paidOut, UUID targetAccountId,
                                        Instant now) {
        if (paidOut.isNegative()) {
            throw new IllegalArgumentException("A payout is never negative");
        }
        AccountClosure closure = new AccountClosure();
        closure.accountId = Objects.requireNonNull(accountId, "accountId");
        closure.cardId = Objects.requireNonNull(cardId, "cardId");
        closure.payout = targetAccountId == null ? Payout.CASH : Payout.TRANSFER;
        closure.paidOutCents = paidOut.amountMinor();
        closure.currency = paidOut.currencyCode();
        closure.targetAccountId = targetAccountId;
        closure.closedAt = Objects.requireNonNull(now, "now");
        return closure;
    }

    @PostLoad
    @PostPersist
    void markStored() {
        stored = true;
    }

    @Override
    public boolean isNew() {
        return !stored;
    }

    @Override
    public UUID getId() {
        return accountId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getCardId() {
        return cardId;
    }

    public Payout getPayout() {
        return payout;
    }

    public Money paidOut() {
        return Money.ofMinor(paidOutCents, currency);
    }

    public UUID getTargetAccountId() {
        return targetAccountId;
    }

    public Instant getClosedAt() {
        return closedAt;
    }
}
