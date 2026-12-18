package com.cartati.issuer.authorization.exception;

/** 409: the Idempotency-Key was already used for another deposit (other account, amount, currency or label). */
public class DepositConflictException extends RuntimeException {

    public DepositConflictException() {
        super("Idempotency-Key already used with other data");
    }
}
