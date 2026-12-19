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
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * Money moved from a current account to a prepaid card (table topups, CFL-121). Written once, never changed.
 * Its id is the Idempotency-Key of the call, so a retried top-up finds this row and moves nothing.
 *
 * <p>Persistable: the id is chosen by the app, so Spring Data cannot guess that the row is new. Without it,
 * save() would silently merge into an existing top-up instead of failing on the duplicate key.
 */
@Entity
@Table(name = "topups")
public class Topup implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID prepaidAccountId;   // credited

    @Column(name = "source_account_id", nullable = false, updatable = false)
    private UUID sourceAccountId;    // debited

    @Column(name = "amount_cents", nullable = false, updatable = false)
    private long amountCents;

    @JdbcTypeCode(SqlTypes.CHAR)    // CHAR(3) in the database
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Transient
    private boolean stored;

    protected Topup() {
        // for JPA
    }

    /** @param topupId the Idempotency-Key of the call */
    public static Topup record(UUID topupId, UUID cardId, UUID sourceAccountId, UUID prepaidAccountId,
                               Money amount, Instant now) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A top-up must be positive");
        }
        Topup topup = new Topup();
        topup.id = Objects.requireNonNull(topupId, "topupId");
        topup.idempotencyKey = topupId.toString();
        topup.cardId = Objects.requireNonNull(cardId, "cardId");
        topup.sourceAccountId = Objects.requireNonNull(sourceAccountId, "sourceAccountId");
        topup.prepaidAccountId = Objects.requireNonNull(prepaidAccountId, "prepaidAccountId");
        topup.amountCents = amount.amountMinor();
        topup.currency = amount.currencyCode();
        topup.createdAt = Objects.requireNonNull(now, "now");
        return topup;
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

    public Money amount() {
        return Money.ofMinor(amountCents, currency);
    }

    /** Is it the same request (card, source account and amount with its currency)? Else the key was reused. */
    public boolean isFor(UUID otherCardId, UUID otherSourceAccountId, Money otherAmount) {
        return cardId.equals(otherCardId) && sourceAccountId.equals(otherSourceAccountId)
                && amount().equals(otherAmount);
    }

    @Override
    public UUID getId() {
        return id;
    }

    public UUID getCardId() {
        return cardId;
    }

    public UUID getPrepaidAccountId() {
        return prepaidAccountId;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
