package com.cartati.card.domain;

/**
 * Status of a line of the card history. Each type allows only some statuses:
 * AUTHORIZATION → AUTORISEE or REFUSEE, REVERSAL → ANNULEE, REFUND → REMBOURSEE, TOPUP → CREDITEE.
 */
public enum OperationStatus {
    AUTORISEE,
    REFUSEE,
    ANNULEE,
    REMBOURSEE,
    CREDITEE;

    public boolean allowedFor(OperationType type) {
        return switch (type) {
            case AUTHORIZATION -> this == AUTORISEE || this == REFUSEE;
            case REVERSAL -> this == ANNULEE;
            case REFUND -> this == REMBOURSEE;
            case TOPUP -> this == CREDITEE;
        };
    }
}
