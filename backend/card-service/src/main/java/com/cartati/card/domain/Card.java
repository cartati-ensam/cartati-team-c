package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A card. The clear card number and CVV never live in this object:
 * only the encrypted number, the masked number and the two HMACs.
 */
@Entity
@Table(name = "cards")
public class Card {

    @Id
    private UUID id;

    @Column(name = "holder_id", nullable = false, updatable = false)
    private UUID holderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "product_type", nullable = false, updatable = false)
    private ProductType productType;

    @Column(name = "pan_encrypted", nullable = false, updatable = false)
    private byte[] panEncrypted;

    @Column(name = "pan_masked", nullable = false, updatable = false)
    private String panMasked;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "pan_hash", nullable = false, unique = true, updatable = false, length = 64)
    private String panHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "cvv_hmac", nullable = false, updatable = false, length = 64)
    private String cvvHmac;

    @Column(name = "expiry_month", nullable = false, updatable = false)
    private short expiryMonth;

    @Column(name = "expiry_year", nullable = false, updatable = false)
    private short expiryYear;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private CardStatus status;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until the first save: Spring Data then knows the card is new

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Card() {
        // for JPA
    }

    @SuppressWarnings("java:S107") // one constructor that takes every secret already protected
    public Card(UUID holderId, ProductType productType, byte[] panEncrypted, String panMasked, String panHash,
                String cvvHmac, int expiryMonth, int expiryYear, UUID accountId, Instant now) {
        this.id = UUID.randomUUID();
        this.holderId = holderId;
        this.productType = productType;
        this.panEncrypted = panEncrypted;
        this.panMasked = panMasked;
        this.panHash = panHash;
        this.cvvHmac = cvvHmac;
        this.expiryMonth = (short) expiryMonth;
        this.expiryYear = (short) expiryYear;
        this.status = CardStatus.ACTIVE;
        this.accountId = accountId;
        this.createdAt = now;
    }

    /**
     * Moves the card to {@code target}. The caller checks the move first with
     * {@link CardStatus#canMoveTo(CardStatus)}; this method refuses a forbidden one anyway.
     */
    public void moveTo(CardStatus target) {
        if (!status.canMoveTo(target)) {
            throw new IllegalStateException("forbidden status change " + status + " -> " + target);
        }
        this.status = target;
    }

    /**
     * Closes a virtual card whose validity is over (CFL-126). A system move, not a holder's one, so it is
     * not in {@link CardStatus#canMoveTo(CardStatus)}: ACTIVE or BLOCKED become CLOSED. An opposed or
     * already closed card stays as it is.
     *
     * @return true if the status changed
     */
    public boolean expire() {
        return close();
    }

    /**
     * Closes the card for good: a virtual card past its validity (CFL-126), or a prepaid card whose balance was
     * paid out (CFL-123). A system move, like {@link #expire()}: ACTIVE or BLOCKED become CLOSED; an opposed
     * card stays OPPOSED (already final) and a closed one stays CLOSED.
     *
     * @return true if the status changed
     */
    public boolean close() {
        if (status == CardStatus.OPPOSED || status == CardStatus.CLOSED) {
            return false;
        }
        this.status = CardStatus.CLOSED;
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getHolderId() {
        return holderId;
    }

    public ProductType getProductType() {
        return productType;
    }

    public String getPanMasked() {
        return panMasked;
    }

    /** The encrypted number, only to decrypt it for the token vault (CFL-133). Never return it in a response. */
    public byte[] getPanEncrypted() {
        return panEncrypted;
    }

    /** The CVV's HMAC, only to compare a CVV in the card check. Never return it in a response. */
    public String getCvvHmac() {
        return cvvHmac;
    }

    public int getExpiryMonth() {
        return expiryMonth;
    }

    public int getExpiryYear() {
        return expiryYear;
    }

    public CardStatus getStatus() {
        return status;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Masked number only: never print a card's secrets. */
    @Override
    public String toString() {
        return "Card[id=" + id + ", pan=" + panMasked + ", status=" + status + "]";
    }
}
