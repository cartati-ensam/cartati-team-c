package com.cartati.issuer.authorization.exception;

/** 404: the issuer knows no card with this id (no card.status.changed received for it). */
public class CardNotFoundException extends RuntimeException {

    public CardNotFoundException() {
        super("Unknown card");
    }
}
