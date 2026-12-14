package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The daily and monthly limits of one card, in cents (card_limits, one row per card).
 * Stored here, applied by issuer-auth-service, which receives them through card.status.changed.
 */
@Entity
@Table(name = "card_limits")
public class CardLimits {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Column(name = "daily_limit_cents", nullable = false)
    private long dailyLimitMinor;

    @Column(name = "monthly_limit_cents", nullable = false)
    private long monthlyLimitMinor;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CardLimits() {
        // for JPA
    }

    public CardLimits(UUID cardId, long dailyLimitMinor, long monthlyLimitMinor, Instant now) {
        this.cardId = cardId;
        this.dailyLimitMinor = dailyLimitMinor;
        this.monthlyLimitMinor = monthlyLimitMinor;
        this.createdAt = now;
    }

    public void change(long dailyLimitMinor, long monthlyLimitMinor) {
        this.dailyLimitMinor = dailyLimitMinor;
        this.monthlyLimitMinor = monthlyLimitMinor;
    }

    public UUID getCardId() {
        return cardId;
    }

    public long getDailyLimitMinor() {
        return dailyLimitMinor;
    }

    public long getMonthlyLimitMinor() {
        return monthlyLimitMinor;
    }
}
