package com.cartati.issuer.authorization.exception;

import java.util.UUID;

/** 404: no account with this id. */
public class AccountNotFoundException extends RuntimeException {

    private final transient UUID accountId;

    public AccountNotFoundException(UUID accountId) {
        super("Unknown account");
        this.accountId = accountId;
    }

    public UUID getAccountId() {
        return accountId;
    }
}
