package com.cartati.issuer.authorization.exception;

/** 403: the card is on an account that is not the caller's. */
public class CardAccessDeniedException extends RuntimeException {

    public CardAccessDeniedException() {
        super("Not the owner of the card");
    }
}
