package com.cartati.card.service;

import java.time.Instant;
import java.util.UUID;

/** The token module of fraud-service, seen from card-service (CFL-133). */
public interface TokenVault {

    /** @throws com.cartati.card.exception.WalletRefusedException TOKEN_SERVICE_UNAVAILABLE on any failure */
    CreatedToken create(UUID cardId, String pan, String deviceId);

    /** Best effort: a failure is logged, never thrown (the token is already refused locally). */
    void revokeQuietly(String token);

    record CreatedToken(String token, Instant expiresAt) {
    }
}
