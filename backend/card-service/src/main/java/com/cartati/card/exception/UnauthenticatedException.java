package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** No usable X-User-Id: the request did not come through the gateway with a valid token. */
public class UnauthenticatedException extends BusinessException {

    public UnauthenticatedException() {
        super("UNAUTHENTICATED", HttpStatus.UNAUTHORIZED, "Utilisateur non identifié");
    }
}
