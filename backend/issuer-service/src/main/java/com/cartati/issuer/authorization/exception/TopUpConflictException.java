package com.cartati.issuer.authorization.exception;

/** 409: the Idempotency-Key was already used for another top-up (other card, source account, amount or currency). */
public class TopUpConflictException extends RuntimeException {

    public TopUpConflictException() {
        super("Idempotency-Key already used with other data");
    }
}
