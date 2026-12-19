package com.cartati.issuer.authorization.exception;

/** 409: the refundId was already used for another payment, amount or currency. */
public class RefundConflictException extends RuntimeException {

    public RefundConflictException() {
        super("refundId already used with other data");
    }
}
