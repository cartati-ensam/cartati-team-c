package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * What a PREPAID card adds to its {@code cards} row (CFL-120): the holder's identification level and the
 * maximum balance it gives. The balance itself lives in issuer-service (a PREPAID account, no overdraft);
 * issuer-service learns the maximum through card.status.changed (maxBalanceMinor) and refuses a top-up above it.
 */
@Entity
@Table(name = "prepaid_cards")
public class PrepaidCard {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_level", nullable = false)
    private KycLevel kycLevel;

    @Column(name = "max_balance_cents", nullable = false)
    private long maxBalanceMinor;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PrepaidCard() {
        // for JPA
    }

    public PrepaidCard(UUID cardId, KycLevel kycLevel, long maxBalanceMinor, Instant now) {
        this.cardId = cardId;
        this.kycLevel = kycLevel;
        this.maxBalanceMinor = maxBalanceMinor;
        this.createdAt = now;
    }

    public UUID getCardId() {
        return cardId;
    }

    public KycLevel getKycLevel() {
        return kycLevel;
    }

    public long getMaxBalanceMinor() {
        return maxBalanceMinor;
    }

    public Instant getClosedAt() {
        return closedAt;
    }

    /** CFL-123: the balance was paid out by issuer-service. The first closing date is kept. */
    public void markClosed(Instant now) {
        if (closedAt == null) {
            closedAt = now;
        }
    }
}
