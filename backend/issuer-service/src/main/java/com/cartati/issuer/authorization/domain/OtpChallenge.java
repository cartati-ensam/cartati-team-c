package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The one-time code asked for an online payment (simplified 3-D Secure, CFL-81).
 *
 * The code is checked against its HASH: whoever reads the database cannot type it. The code is valid
 * until expiresAt and accepts a limited number of wrong attempts (the database refuses more than 3).
 *
 * CFL-84: the code is also kept ENCRYPTED (AES-GCM, OtpService), only so that its owner can read it in the
 * app, and only while the payment waits for it: forgetCode() wipes it once the payment is decided.
 *
 * No @Version: two OTPs for the same payment never run at the same time, because the
 * authorization row of the payment is locked while its OTP is checked.
 */
@Entity
@Table(name = "otp_challenges")
public class OtpChallenge {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id")
    private UUID id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;      // authorizations.transaction_id (foreign key)

    @Column(name = "code_hash", nullable = false, updatable = false)
    private String codeHash;         // HMAC of the code, never the code

    @Column(name = "code_encrypted")
    private String codeEncrypted;    // AES-GCM of the code (Base64), null once the payment is decided

    @Column(name = "attempts", nullable = false)
    private short attempts;          // wrong attempts so far (SMALLINT, 0..3)

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OtpChallenge() {
        // for JPA
    }

    private OtpChallenge(UUID transactionId, String codeHash, String codeEncrypted, Instant expiresAt,
                         Instant now) {
        this.transactionId = transactionId;
        this.codeHash = codeHash;
        this.codeEncrypted = codeEncrypted;
        this.expiresAt = expiresAt;
        this.createdAt = now;
        this.attempts = 0;
    }

    /** A new challenge with no attempt yet. Give it the hash of the code, never the code. */
    public static OtpChallenge create(UUID transactionId, String codeHash, Instant expiresAt, Instant now) {
        return new OtpChallenge(transactionId, codeHash, null, expiresAt, now);
    }

    /**
     * Same, with the code encrypted for its owner (CFL-84). Give it OtpService.encrypt(...), never the code.
     */
    public static OtpChallenge create(UUID transactionId, String codeHash, String codeEncrypted,
                                      Instant expiresAt, Instant now) {
        return new OtpChallenge(transactionId, codeHash, codeEncrypted, expiresAt, now);
    }

    /** The payment is decided: the code is of no use any more, nobody can read it again. */
    public void forgetCode() {
        this.codeEncrypted = null;
    }

    /** True once the validity is over: a right code typed too late is refused too. */
    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    /** One more wrong code. */
    public void recordFailedAttempt() {
        attempts++;
    }

    /** How many wrong codes may still be typed, never below 0. */
    public int attemptsLeft(int maxAttempts) {
        return Math.max(0, maxAttempts - attempts);
    }

    public UUID getId() {
        return id;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public String getCodeEncrypted() {
        return codeEncrypted;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** No hash, no encrypted code: a challenge printed in a log or an exception says nothing about the code. */
    @Override
    public String toString() {
        return "OtpChallenge[transactionId=" + transactionId + ", attempts=" + attempts
                + ", expiresAt=" + expiresAt + "]";
    }
}
