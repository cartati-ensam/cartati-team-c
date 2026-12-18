package com.cartati.issuer.authorization.exception;

/** 409: this Idempotency-Key already opened an account with other data (owner, type or currency). */
public class AccountConflictException extends RuntimeException {

    public AccountConflictException() {
        super("Idempotency-Key already used with other data");
    }
}
