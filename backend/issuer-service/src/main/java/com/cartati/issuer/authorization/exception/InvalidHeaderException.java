package com.cartati.issuer.authorization.exception;

/** 400: a required header is missing or wrong (for example Idempotency-Key). */
public class InvalidHeaderException extends RuntimeException {

    private final String header;

    public InvalidHeaderException(String header) {
        super("Invalid header " + header);
        this.header = header;
    }

    public String getHeader() {
        return header;
    }
}
