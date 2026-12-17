package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** The caller is identified but this data belongs to another cardholder. */
public class ForbiddenException extends BusinessException {

    public ForbiddenException() {
        super("FORBIDDEN", HttpStatus.FORBIDDEN, "Accès refusé");
    }
}
