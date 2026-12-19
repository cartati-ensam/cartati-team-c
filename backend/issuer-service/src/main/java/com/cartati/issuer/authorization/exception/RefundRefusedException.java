package com.cartati.issuer.authorization.exception;

import java.util.UUID;

/** The refund breaks a rule: nothing was credited. */
public class RefundRefusedException extends RuntimeException {

    public enum Reason {
        /** 409: the payment was refused, cancelled or never finished: no money to give back. */
        PAYMENT_NOT_APPROVED,
        /** 409: the refunds of this payment would give back more than it took. */
        EXCEEDS_PAYMENT,
        /** 409: the account of the payment is CLOSED, it receives nothing. */
        ACCOUNT_CLOSED,
        /** 400: the refund is not in the currency of the payment. */
        OTHER_CURRENCY
    }

    private final Reason reason;
    private final transient UUID transactionId;

    public RefundRefusedException(Reason reason, UUID transactionId) {
        super("Refund refused: " + reason);
        this.reason = reason;
        this.transactionId = transactionId;
    }

    public Reason getReason() {
        return reason;
    }

    public UUID getTransactionId() {
        return transactionId;
    }
}
