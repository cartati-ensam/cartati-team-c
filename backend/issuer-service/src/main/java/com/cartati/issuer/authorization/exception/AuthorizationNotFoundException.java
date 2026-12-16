package com.cartati.issuer.authorization.exception;

import java.util.UUID;

/** The issuer never received this transactionId. Answered with 404 (contracts/switch-issuer.yaml). */
public class AuthorizationNotFoundException extends RuntimeException {

    private final UUID transactionId;

    public AuthorizationNotFoundException(UUID transactionId) {
        super("Transaction inconnue");
        this.transactionId = transactionId;
    }

    public UUID getTransactionId() {
        return transactionId;
    }
}
