package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Copy of a card's LIMITS, fed by the event card.status.changed (card-service).
 * Used by rule 3 (limits). There is no status and no expiry here on purpose:
 * they are asked LIVE to card-service for every payment, never read from this copy.
 *
 * CFL-74 only reads it. Writing it (the RabbitMQ consumer) is another task.
 */
@Entity
@Table(name = "card_snapshots")
public class CardSnapshot {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(name = "daily_limit_cents", nullable = false)
    private long dailyLimitCents;

    @Column(name = "monthly_limit_cents", nullable = false)
    private long monthlyLimitCents;

    @Column(name = "max_balance_cents")
    private Long maxBalanceCents;    // PREPAID only, else null

    @Column(name = "sequence", nullable = false)
    private long sequence;           // cards.version of the last event: an older event is ignored

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CardSnapshot() {
        // for JPA
    }

    public UUID getCardId() {
        return cardId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public long getDailyLimitCents() {
        return dailyLimitCents;
    }

    public long getMonthlyLimitCents() {
        return monthlyLimitCents;
    }

    public Long getMaxBalanceCents() {
        return maxBalanceCents;
    }

    public long getSequence() {
        return sequence;
    }
}
