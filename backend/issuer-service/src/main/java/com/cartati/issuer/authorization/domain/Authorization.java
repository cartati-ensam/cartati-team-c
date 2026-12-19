package com.cartati.issuer.authorization.domain;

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

    /**
     * An online payment waiting for its one-time code (CFL-81). Nothing is debited and the
     * limits and balance are not checked yet: that happens once the right code is typed.
     * Saved WITHOUT the account id: it is set by the final decision, only if the account exists
     * (authorizations.account_id is a foreign key to accounts).
     */
    public static Authorization otpRequired(UUID transactionId, UUID cardId, long amountCents, String currency,
                                            String merchantId, String panMasked, Instant now) {
        Authorization a = new Authorization(transactionId, null, cardId, amountCents, currency,
                merchantId, panMasked, now);
        a.status = AuthorizationStatus.OTP_REQUIRED;
        a.otpRequired = true;
        return a;
    }

    /**
     * A reversal that arrived before its authorization (CFL-88): only the transactionId is known. The row
     * takes the primary key, so the late authorization cannot be saved and reserves nothing.
     */
    public static Authorization reversedBeforeAuthorization(UUID transactionId, Instant now) {
        Authorization a = new Authorization();
        a.transactionId = transactionId;
        a.status = AuthorizationStatus.ANNULEE;
        a.createdAt = now;
        a.updatedAt = now;
        return a;
    }

    /** OTP_REQUIRED -> AUTORISEE: the right code was typed, then the limits and balance are fine. */
    public void approve(UUID accountId, String authorizationCode, Instant now) {
        requireWaitingForOtp(AuthorizationStatus.AUTORISEE);
        this.status = AuthorizationStatus.AUTORISEE;
        this.accountId = accountId;
        this.authorizationCode = authorizationCode;
        this.updatedAt = now;
    }

    /** OTP_REQUIRED -> REFUSEE: wrong or expired code, card blocked meanwhile, limits or balance. */
    public void refuse(UUID accountId, RefusalCode refusalCode, Instant now) {
        requireWaitingForOtp(AuthorizationStatus.REFUSEE);
        this.status = AuthorizationStatus.REFUSEE;
        this.accountId = accountId;
        this.refusalCode = refusalCode;
        this.updatedAt = now;
    }

    /** AUTORISEE | OTP_REQUIRED -> ANNULEE (CFL-88). The authorization code is kept. REFUSEE and ANNULEE are final. */
    public void reverse(Instant now) {
        if (status != AuthorizationStatus.AUTORISEE && status != AuthorizationStatus.OTP_REQUIRED) {
            throw new IllegalStateException("Transition " + status + " -> ANNULEE not allowed");
        }
        this.status = AuthorizationStatus.ANNULEE;
        this.updatedAt = now;
    }

    /** True for the marker of a reversal that arrived first: the only row without amount (V2 check). */
    public boolean isReversedBeforeAuthorization() {
        return status == AuthorizationStatus.ANNULEE && amountCents == null;
    }

    /** common.yaml: OTP_REQUIRED -> AUTORISEE | REFUSEE | ANNULEE. A final decision never changes. */
    private void requireWaitingForOtp(AuthorizationStatus target) {
        if (status != AuthorizationStatus.OTP_REQUIRED) {
            throw new IllegalStateException("Transition " + status + " -> " + target + " not allowed");
        }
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
