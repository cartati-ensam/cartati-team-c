package com.cartati.issuer.authorization.exception;

/** 401: no X-User-Id. The gateway sets it from the JWT, so the call did not come through the gateway. */
public class UnauthenticatedException extends RuntimeException {

    public UnauthenticatedException() {
        super("No X-User-Id");
    }
}
