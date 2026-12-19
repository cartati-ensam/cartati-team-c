package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A card added to a phone's wallet (table wallet_provisions, V2). card-service keeps only the token reference:
 * the real number is in the vault of fraud-service, and the deviceId is never stored here.
 */
@Entity
@Table(name = "wallet_provisions")
public class WalletProvision {

    public static final String ACTIVE = "ACTIVE";
    public static final String REVOKED = "REVOKED";

    @Id
    private UUID id;

    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;

    @Column(name = "token_ref", nullable = false, updatable = false, length = 64)
    private String tokenRef;

    @Column(nullable = false, length = 10)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WalletProvision() {
    }

    public WalletProvision(UUID cardId, String tokenRef, Instant now) {
        this.id = UUID.randomUUID();
        this.cardId = cardId;
        this.tokenRef = tokenRef;
        this.status = ACTIVE;
        this.createdAt = now;
    }

    public void revoke() {
        this.status = REVOKED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCardId() {
        return cardId;
    }

    public String getTokenRef() {
        return tokenRef;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
