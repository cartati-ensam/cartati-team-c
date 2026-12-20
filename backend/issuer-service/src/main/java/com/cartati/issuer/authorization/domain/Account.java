package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.cartati.common.money.Money;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * The money of a cardholder: the only place in CARTATI that holds a balance (CFL-75).
 *
 * <pre>
 *   balance    the money on the account
 *   hold       the money reserved by approved payments, not captured yet
 *   available  balance − hold: what can still be spent
 * </pre>
 *
 * An approved payment RESERVES its amount ({@link #reserve}): the balance does not move until the
 * capture ({@link #capture}, CFL-159). Amounts are {@link Money}: cents with their currency, never double.
 * Stored in cents (long) in the database. Changing a balance needs the row lock
 * (AccountRepository.findByIdForUpdate), inside a transaction.
 */
@Entity
@Table(name = "accounts")
public class Account {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false)
    private AccountType accountType;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;        // the cardholder (users.id)

    @Column(name = "agent_id", nullable = false, updatable = false)
    private UUID agentId;            // the agent who opened the account

    @JdbcTypeCode(SqlTypes.CHAR)    // CHAR(3) in the database, like authorizations.currency
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AccountStatus status;

    @Column(name = "balance_cents", nullable = false)
    private long balanceCents;

    @Column(name = "hold_cents", nullable = false)
    private long holdCents;          // reserved money, not yet captured

    @Column(name = "idempotency_key", updatable = false, length = 64)
    private String idempotencyKey;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Account() {
        // for JPA
    }

    /** A new empty account, opened by an agent for a cardholder. */
    public static Account open(UUID ownerUserId, AccountType type, String currency, UUID agentId,
                               String idempotencyKey, Instant now) {
        Account account = new Account();
        account.id = UUID.randomUUID();
        account.ownerUserId = Objects.requireNonNull(ownerUserId, "ownerUserId");
        account.accountType = Objects.requireNonNull(type, "type");
        account.currency = Money.zero(currency).currencyCode();   // refuses a code that is not ISO 4217
        account.agentId = Objects.requireNonNull(agentId, "agentId");
        account.idempotencyKey = idempotencyKey;
        account.status = AccountStatus.ACTIVE;
        account.balanceCents = 0;
        account.holdCents = 0;
        account.createdAt = Objects.requireNonNull(now, "now");
        return account;
    }

    public Money balance() {
        return Money.ofMinor(balanceCents, currency);
    }

    public Money hold() {
        return Money.ofMinor(holdCents, currency);
    }

    /** Money that can still be spent: balance minus what is already reserved. */
    public Money available() {
        return balance().minus(hold());
    }

    /** Is this amount in the account's currency? An account only pays in its own currency. */
    public boolean holds(String otherCurrency) {
        return currency.equals(otherCurrency);
    }

    /** Rule 4: is there enough money for this amount? No overdraft, for CHECKING as for PREPAID. */
    public boolean canPay(Money amount) {
        return !amount.isGreaterThan(available());
    }

    /**
     * An approved payment: the amount is reserved, the balance does not move until the capture.
     *
     * @throws IllegalArgumentException if the amount is not positive or not in the account's currency
     * @throws IllegalStateException    if there is not enough available money (check {@link #canPay} first)
     */
    public void reserve(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A reservation must be positive");
        }
        if (!canPay(amount)) {
            throw new IllegalStateException("Not enough available money to reserve");
        }
        holdCents = hold().plus(amount).amountMinor();   // plus() refuses another currency
    }

    /**
     * A reversed payment (CFL-88): its reserved amount is available again, the balance never moved.
     *
     * @throws IllegalArgumentException if the amount is not positive or not in the account's currency
     * @throws IllegalStateException    if less than this amount is reserved
     */
    public void release(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A release must be positive");
        }
        if (amount.isGreaterThan(hold())) {
            throw new IllegalStateException("Cannot release more than what is reserved");
        }
        holdCents = hold().minus(amount).amountMinor();   // refuses another currency
    }

    /**
     * A captured payment (CFL-159): its reservation ends and the captured amount leaves for good. The rest of a
     * partial capture is available again.
     *
     * @param reserved what the payment reserved
     * @param captured at most {@code reserved}
     * @throws IllegalArgumentException if captured is not positive, above reserved, or in another currency
     * @throws IllegalStateException    if less than {@code reserved} is reserved on the account
     */
    public void capture(Money reserved, Money captured) {
        if (!captured.isPositive() || captured.isGreaterThan(reserved)) {
            throw new IllegalArgumentException("A capture is positive and at most the reserved amount");
        }
        release(reserved);
        balanceCents = balance().minus(captured).amountMinor();
    }

    /**
     * Money received, cash at the counter (CFL-156), a top-up (CFL-121) or a refund (CFL-110): the balance
     * goes up at once.
     *
     * @throws IllegalArgumentException if the amount is not positive or not in the account's currency
     * @throws IllegalStateException    if the account is closed (check {@link #isClosed} first)
     */
    public void deposit(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A deposit must be positive");
        }
        if (isClosed()) {
            throw new IllegalStateException("A closed account receives nothing");
        }
        balanceCents = balance().plus(amount).amountMinor();   // plus() refuses another currency
    }

    /**
     * Money moved to a prepaid card (CFL-121): the balance goes down at once. No reservation: unlike a payment,
     * nothing is captured later. Money already reserved by payments cannot leave.
     *
     * @throws IllegalArgumentException if the amount is not positive or not in the account's currency
     * @throws IllegalStateException    if the account is closed or has not enough available money
     *                                  (check {@link #isClosed} and {@link #canPay} first)
     */
    public void withdraw(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A withdrawal must be positive");
        }
        if (isClosed()) {
            throw new IllegalStateException("Nothing leaves a closed account this way");
        }
        if (!canPay(amount)) {
            throw new IllegalStateException("Not enough available money to withdraw");
        }
        balanceCents = balance().minus(amount).amountMinor();   // refuses another currency
    }

    /**
     * Closing a prepaid account (CFL-123): the whole balance leaves, the account is CLOSED for good.
     *
     * @return what is paid out, zero for an empty account
     * @throws IllegalStateException if already closed, or if money is still reserved by a payment
     */
    public Money closeAndPayOut() {
        if (isClosed()) {
            throw new IllegalStateException("Already closed");
        }
        if (hold().isPositive()) {
            throw new IllegalStateException("A payment is not captured yet");
        }
        Money paidOut = balance();
        balanceCents = 0;
        status = AccountStatus.CLOSED;
        return paidOut;
    }

    public boolean isClosed() {
        return status == AccountStatus.CLOSED;
    }

    /** Can this user read the account? Only its owner. */
    public boolean isOwnedBy(UUID userId) {
        return ownerUserId.equals(userId);
    }

    public UUID getId() {
        return id;
    }

    public AccountType getAccountType() {
        return accountType;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public UUID getAgentId() {
        return agentId;
    }

    public String getCurrency() {
        return currency;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "Account[id=" + id + ", type=" + accountType + ", status=" + status + ", currency=" + currency + "]";
    }
}
