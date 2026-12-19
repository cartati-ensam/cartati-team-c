package com.cartati.card.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The 3 rules of a temporary virtual card (CFL-126, cahier §4), fixed at creation and never changed:
 * <ul>
 *   <li>single use, and in any case valid only a few hours ({@code validUntil});</li>
 *   <li>a maximum amount per payment;</li>
 *   <li>optionally, one merchant only.</li>
 * </ul>
 * The card itself (number, CVV, status) is a normal row of {@code cards} with product type VIRTUAL.
 * CFL-128 applies these rules in the card check ({@link #check}).
 */
@Entity
@Table(name = "virtual_cards")
public class VirtualCard {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Column(name = "parent_card_id", nullable = false, updatable = false)
    private UUID parentCardId;

    @Column(name = "single_use", nullable = false, updatable = false)
    private boolean singleUse;

    @Column(name = "max_amount_cents", nullable = false, updatable = false)
    private long maxAmountMinor;

    @Column(name = "merchant_id", updatable = false, length = 64)
    private String merchantId;

    @Column(name = "valid_until", nullable = false, updatable = false)
    private Instant validUntil;

    @Column(name = "idempotency_key", nullable = false, unique = true, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "used_at", insertable = false, updatable = false)
    private Instant usedAt;   // first accepted payment (CFL-128), written by CardOperationService only

    protected VirtualCard() {
        // for JPA
    }

    @SuppressWarnings("java:S107")
    public VirtualCard(UUID cardId, UUID parentCardId, boolean singleUse, long maxAmountMinor, String merchantId,
                       Instant validUntil, UUID idempotencyKey, Instant now) {
        this.cardId = cardId;
        this.parentCardId = parentCardId;
        this.singleUse = singleUse;
        this.maxAmountMinor = maxAmountMinor;
        this.merchantId = merchantId;
        this.validUntil = validUntil;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = now;
    }

    /** True if a second request with the same Idempotency-Key asks for exactly this card. */
    public boolean sameRequest(UUID parentCardId, boolean singleUse, long maxAmountMinor, String merchantId,
                               int validityHours) {
        return this.parentCardId.equals(parentCardId)
                && this.singleUse == singleUse
                && this.maxAmountMinor == maxAmountMinor
                && Objects.equals(this.merchantId, merchantId)
                && Duration.between(createdAt, validUntil).toHours() == validityHours;
    }

    public UUID getCardId() {
        return cardId;
    }

    public UUID getParentCardId() {
        return parentCardId;
    }

    public boolean isSingleUse() {
        return singleUse;
    }

    public long getMaxAmountMinor() {
        return maxAmountMinor;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public Instant getValidUntil() {
        return validUntil;
    }

    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    /** The virtual-card rules of the card check (CFL-128), in the contract's order; null if all pass. */
    public CardCheckResult check(long amountMinor, String requestMerchantId, Instant now) {
        if (!now.isBefore(validUntil)) {
            return CardCheckResult.VIRTUAL_EXPIRED;
        }
        if (singleUse && usedAt != null) {
            return CardCheckResult.VIRTUAL_ALREADY_USED;
        }
        if (amountMinor > maxAmountMinor) {
            return CardCheckResult.VIRTUAL_AMOUNT_EXCEEDED;
        }
        if (merchantId != null && !merchantId.equals(requestMerchantId)) {   // no merchantId sent: refused too
            return CardCheckResult.VIRTUAL_WRONG_MERCHANT;
        }
        return null;
    }

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(validUntil);
    }
}
