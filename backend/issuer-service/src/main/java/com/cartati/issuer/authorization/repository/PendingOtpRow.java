package com.cartati.issuer.authorization.repository;

import java.time.Instant;
import java.util.UUID;

/**
 * A payment waiting for its one-time code, read by OtpChallengeRepository.findPending (CFL-84).
 * The code is still encrypted here; toString never shows it.
 */
public record PendingOtpRow(UUID transactionId, String codeEncrypted, Long amountCents, String currency,
                            String merchantId, String maskedPan, Instant expiresAt) {

    @Override
    public String toString() {
        return "PendingOtpRow[transactionId=" + transactionId + ", expiresAt=" + expiresAt + "]";
    }
}
