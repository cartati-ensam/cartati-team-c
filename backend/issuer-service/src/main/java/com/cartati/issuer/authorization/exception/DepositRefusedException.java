package com.cartati.issuer.authorization.exception;

/** 422: the deposit breaks a business rule. The code is specific to issuer-service (common.yaml allows it). */
public class DepositRefusedException extends RuntimeException {

    public enum Reason {
        /** The account is CLOSED: it receives nothing. */
        ACCOUNT_CLOSED,
        /** A prepaid account would hold more than the maxBalanceMinor of its card (identification level). */
        MAX_BALANCE_EXCEEDED
    }

    private final Reason reason;

    public DepositRefusedException(Reason reason) {
        super("Deposit refused: " + reason);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
