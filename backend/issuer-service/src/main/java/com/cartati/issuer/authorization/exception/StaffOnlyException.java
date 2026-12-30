package com.cartati.issuer.authorization.exception;

/** 403: only an AGENT or an ADMIN may do this. */
public class StaffOnlyException extends RuntimeException {

    public StaffOnlyException() {
        super("AGENT or ADMIN role required");
    }
}
