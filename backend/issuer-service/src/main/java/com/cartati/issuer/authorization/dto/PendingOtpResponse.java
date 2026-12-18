package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * GET /api/issuer/otp/pending (CFL-84, ISS-06): the code the cardholder types on the merchant page.
 * merchantId, not a merchant name: the issuer only receives the id from the switch.
 * toString never shows the code: this object may end up in a log.
 */
public record PendingOtpResponse(UUID transactionId, String code, long amountMinor, String currency,
                                 String merchantId, String maskedPan, Instant expiresAt) {

    @Override
    public String toString() {
        return "PendingOtpResponse[transactionId=" + transactionId + ", code=******, expiresAt=" + expiresAt + "]";
    }
}
