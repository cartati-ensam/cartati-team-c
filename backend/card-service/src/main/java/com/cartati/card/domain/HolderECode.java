package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The e-code of a cardholder (CFL-167): the code he types before the full details of a card are shown.
 * Only its BCrypt hash is kept. 5 wrong tries in a row lock it; a right one resets the counter.
 */
@Entity
@Table(name = "holder_ecodes")
public class HolderECode {

    public static final int MAX_FAILED_ATTEMPTS = 5;

    @Id
    @Column(name = "holder_id")
    private UUID holderId;

    @Column(name = "code_hash", nullable = false)
    private String codeHash;

    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;

    @Column(name = "locked_at")
    private Instant lockedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected HolderECode() {
        // for JPA
    }

    public HolderECode(UUID holderId, String codeHash, Instant now) {
        this.holderId = holderId;
        this.codeHash = codeHash;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public boolean isLocked() {
        return lockedAt != null;
    }

    /** A wrong code: one more failure, locked at the 5th. */
    public void registerFailure(Instant now) {
        failedAttempts++;
        if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
            lockedAt = now;
        }
        updatedAt = now;
    }

    /** The right code: the counter starts again from zero. */
    public void registerSuccess(Instant now) {
        if (failedAttempts != 0) {
            failedAttempts = 0;
            updatedAt = now;
        }
    }

    public int remainingAttempts() {
        return Math.max(0, MAX_FAILED_ATTEMPTS - failedAttempts);
    }

    public UUID getHolderId() {
        return holderId;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public int getFailedAttempts() {
        return failedAttempts;
    }

    public Instant getLockedAt() {
        return lockedAt;
    }
}
