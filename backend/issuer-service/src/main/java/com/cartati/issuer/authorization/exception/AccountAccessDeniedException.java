package com.cartati.issuer.authorization.exception;

/** 403: the account exists but is not the caller's. */
public class AccountAccessDeniedException extends RuntimeException {

    public AccountAccessDeniedException() {
        super("Not the owner of the account");
    }
}
