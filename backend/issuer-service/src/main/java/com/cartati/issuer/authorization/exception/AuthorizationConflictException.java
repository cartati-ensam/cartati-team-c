package com.cartati.issuer.authorization.exception;

import java.util.UUID;

/**
 * A known transactionId came back with different business data (amount, currency or merchant).
 * Answered with 409 Conflict (contracts/switch-issuer.yaml). The stored decision is not changed.
 */
public class AuthorizationConflictException extends RuntimeException {

    private final UUID transactionId;

    public AuthorizationConflictException(UUID transactionId) {
        super("transactionId déjà utilisé avec d'autres données");
        this.transactionId = transactionId;
    }

    public UUID getTransactionId() {
        return transactionId;
    }
}
