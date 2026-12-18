package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.cartati.common.money.Money;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Cash brought to the counter and credited to an account (table deposits, CFL-156). Written once, never
 * changed. Keeps who took the cash (createdBy) and the Idempotency-Key, so a retried deposit credits once.
 */
@Entity
@Table(name = "deposits")
public class Deposit {

    @Id
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "amount_cents", nullable = false, updatable = false)
    private long amountCents;

    @JdbcTypeCode(SqlTypes.CHAR)    // CHAR(3) in the database
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "label", updatable = false, length = 100)
    private String label;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;          // the agent: X-User-Id of the call

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Deposit() {
        // for JPA
    }

    public static Deposit record(UUID accountId, Money amount, String label, UUID createdBy,
                                 String idempotencyKey, Instant now) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A deposit must be positive");
        }
        Deposit deposit = new Deposit();
        deposit.id = UUID.randomUUID();
        deposit.accountId = Objects.requireNonNull(accountId, "accountId");
        deposit.amountCents = amount.amountMinor();
        deposit.currency = amount.currencyCode();
        deposit.label = label;
        deposit.createdBy = Objects.requireNonNull(createdBy, "createdBy");
        deposit.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        deposit.createdAt = Objects.requireNonNull(now, "now");
        return deposit;
    }

    public Money amount() {
        return Money.ofMinor(amountCents, currency);
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getLabel() {
        return label;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
