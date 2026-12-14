package com.cartati.issuer.domain;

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
 * The issuer's decision for one payment. Primary key = transactionId (created by acquirer-service):
 * the same request received twice finds this row and gets the same answer back, without a second debit.
 *
 * Never the full card number here: only the masked one (497010******1234). No CVV, no OTP.
 */
@Entity
@Table(name = "authorizations")
public class Authorization {

    @Id
    @Column(name = "transaction_id")
    private UUID transactionId;

    @Column(name = "account_id")
    private UUID accountId;          // null when the card is unknown

    @Column(name = "card_id")
    private UUID cardId;             // card_db.cards.id, null when the card is unknown

    @Column(name = "amount_cents")
    private Long amountCents;        // null only for a reversal that arrived first

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", length = 3)
    private String currency;

    @Column(name = "merchant_id")
    private String merchantId;

    @Column(name = "pan_masked")
    private String panMasked;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AuthorizationStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "refusal_code")
    private RefusalCode refusalCode; // set exactly when status = REFUSEE

    @Column(name = "authorization_code")
    private String authorizationCode; // set when status = AUTORISEE

    @Column(name = "otp_required", nullable = false)
    private boolean otpRequired;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;            // null until the first save: Spring Data then knows the row is new

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Authorization() {
        // for JPA
    }

    private Authorization(UUID transactionId, UUID accountId, UUID cardId, long amountCents, String currency,
                          String merchantId, String panMasked, Instant now) {
        this.transactionId = transactionId;
        this.accountId = accountId;
        this.cardId = cardId;
        this.amountCents = amountCents;
        this.currency = currency;
        this.merchantId = merchantId;
        this.panMasked = panMasked;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** An approved payment. The authorization code is given back to any duplicate request. */
    @SuppressWarnings("java:S107")
    public static Authorization approved(UUID transactionId, UUID accountId, UUID cardId, long amountCents,
                                         String currency, String merchantId, String panMasked,
                                         String authorizationCode, Instant now) {
        Authorization a = new Authorization(transactionId, accountId, cardId, amountCents, currency,
                merchantId, panMasked, now);
        a.status = AuthorizationStatus.AUTORISEE;
        a.authorizationCode = authorizationCode;
        return a;
    }

    /**
     * A refused payment, with its true reason. accountId, cardId and panMasked are null
     * when card-service does not know the card.
     */
    @SuppressWarnings("java:S107")
    public static Authorization refused(UUID transactionId, UUID accountId, UUID cardId, long amountCents,
                                        String currency, String merchantId, String panMasked,
                                        RefusalCode refusalCode, Instant now) {
        Authorization a = new Authorization(transactionId, accountId, cardId, amountCents, currency,
                merchantId, panMasked, now);
        a.status = AuthorizationStatus.REFUSEE;
        a.refusalCode = refusalCode;
        return a;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getCardId() {
        return cardId;
    }

    public Long getAmountCents() {
        return amountCents;
    }

    public String getCurrency() {
        return currency;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public String getPanMasked() {
        return panMasked;
    }

    public AuthorizationStatus getStatus() {
        return status;
    }

    public RefusalCode getRefusalCode() {
        return refusalCode;
    }

    public String getAuthorizationCode() {
        return authorizationCode;
    }

    public boolean isOtpRequired() {
        return otpRequired;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
