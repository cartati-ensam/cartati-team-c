package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.cartati.common.money.Money;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One movement of money on an account (table ledger_entries). Written once and never changed.
 * The reconciliation module compares these lines with the clearing file on (operation_id, entry_type).
 * The pair is UNIQUE in the database: the same payment is never written twice, whatever the retries.
 */
@Entity
@Table(name = "ledger_entries")
public class LedgerEntry {

    @Id
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "transaction_id", updatable = false)
    private UUID transactionId;      // null for a top-up

    @Column(name = "operation_id", nullable = false, updatable = false)
    private UUID operationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, updatable = false)
    private LedgerEntryType entryType;

    @Column(name = "amount_cents", nullable = false, updatable = false)
    private long amountCents;        // always positive

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected LedgerEntry() {
        // for JPA
    }

    /** An approved payment of {@code amount} on the account: operation_id = transactionId. */
    public static LedgerEntry debit(UUID accountId, UUID transactionId, Money amount, Instant now) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A ledger amount is always positive");
        }
        LedgerEntry entry = new LedgerEntry();
        entry.id = UUID.randomUUID();
        entry.accountId = Objects.requireNonNull(accountId, "accountId");
        entry.transactionId = Objects.requireNonNull(transactionId, "transactionId");
        entry.operationId = transactionId;
        entry.entryType = LedgerEntryType.DEBIT;
        entry.amountCents = amount.amountMinor();
        entry.createdAt = Objects.requireNonNull(now, "now");
        return entry;
    }

    /**
     * Cancels a payment (CFL-88): same account, transaction and amount as its DEBIT line, which stays.
     * operation_id = transactionId; UNIQUE (operation_id, entry_type): a payment is reversed once.
     */
    public static LedgerEntry reversalOf(LedgerEntry debit, Instant now) {
        if (debit.entryType != LedgerEntryType.DEBIT) {
            throw new IllegalArgumentException("Only a DEBIT can be reversed");
        }
        LedgerEntry entry = new LedgerEntry();
        entry.id = UUID.randomUUID();
        entry.accountId = debit.accountId;
        entry.transactionId = debit.transactionId;
        entry.operationId = debit.operationId;
        entry.entryType = LedgerEntryType.REVERSAL;
        entry.amountCents = debit.amountCents;
        entry.createdAt = Objects.requireNonNull(now, "now");
        return entry;
    }

    /** The final debit of a payment (CFL-159), at most what its DEBIT line reserved. One per payment. */
    public static LedgerEntry capture(LedgerEntry debit, Money captured, Instant now) {
        return endOf(debit, LedgerEntryType.CAPTURE, captured, now);
    }

    /** Reserved money that will not be captured (CFL-159): all of the DEBIT line, or the rest of a partial capture. */
    public static LedgerEntry release(LedgerEntry debit, Money amount, Instant now) {
        return endOf(debit, LedgerEntryType.RELEASE, amount, now);
    }

    private static LedgerEntry endOf(LedgerEntry debit, LedgerEntryType type, Money amount, Instant now) {
        if (debit.entryType != LedgerEntryType.DEBIT) {
            throw new IllegalArgumentException("Only a DEBIT can be captured or released");
        }
        if (amount.amountMinor() > debit.amountCents) {
            throw new IllegalArgumentException("Not more than the reserved amount");
        }
        LedgerEntry entry = withoutTransaction(type, debit.accountId, debit.operationId, amount, now);
        entry.transactionId = debit.transactionId;
        return entry;
    }

    /**
     * Money given back by a merchant (CFL-110): operation_id = refundId, transaction_id = the payment.
     * A payment can have several of them. The reconciliation compares them with the clearing file.
     */
    public static LedgerEntry refund(UUID accountId, UUID transactionId, UUID refundId, Money amount, Instant now) {
        LedgerEntry entry = withoutTransaction(LedgerEntryType.REFUND, accountId, refundId, amount, now);
        entry.transactionId = Objects.requireNonNull(transactionId, "transactionId");
        return entry;
    }

    /** Cash deposited at the counter (CFL-156): operation_id = deposits.id, no transaction. */
    public static LedgerEntry deposit(UUID accountId, UUID depositId, Money amount, Instant now) {
        return withoutTransaction(LedgerEntryType.DEPOSIT, accountId, depositId, amount, now);
    }

    /** Money received by a prepaid account (CFL-121): operation_id = topups.id, no transaction. */
    public static LedgerEntry topup(UUID prepaidAccountId, UUID topupId, Money amount, Instant now) {
        return withoutTransaction(LedgerEntryType.TOPUP, prepaidAccountId, topupId, amount, now);
    }

    /** The same money leaving the current account (CFL-121): same operation_id as the TOPUP line. */
    public static LedgerEntry topupDebit(UUID sourceAccountId, UUID topupId, Money amount, Instant now) {
        return withoutTransaction(LedgerEntryType.TOPUP_DEBIT, sourceAccountId, topupId, amount, now);
    }

    /** The balance of a prepaid account leaving it at its closing (CFL-123): operation_id = that account. */
    public static LedgerEntry closurePayout(UUID closedAccountId, Money amount, Instant now) {
        return withoutTransaction(LedgerEntryType.CLOSURE_PAYOUT, closedAccountId, closedAccountId, amount, now);
    }

    /** The same money received by a current account of the same holder (CFL-123). */
    public static LedgerEntry closureCredit(UUID targetAccountId, UUID closedAccountId, Money amount, Instant now) {
        return withoutTransaction(LedgerEntryType.CLOSURE_CREDIT, targetAccountId, closedAccountId, amount, now);
    }

    private static LedgerEntry withoutTransaction(LedgerEntryType type, UUID accountId, UUID operationId,
                                                  Money amount, Instant now) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A ledger amount is always positive");
        }
        LedgerEntry entry = new LedgerEntry();
        entry.id = UUID.randomUUID();
        entry.accountId = Objects.requireNonNull(accountId, "accountId");
        entry.transactionId = null;
        entry.operationId = Objects.requireNonNull(operationId, "operationId");
        entry.entryType = type;
        entry.amountCents = amount.amountMinor();
        entry.createdAt = Objects.requireNonNull(now, "now");
        return entry;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getOperationId() {
        return operationId;
    }

    public LedgerEntryType getEntryType() {
        return entryType;
    }

    public long getAmountCents() {
        return amountCents;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
