package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/**
 * Expected business error. Each subclass carries a stable code (read by the other teams
 * and the frontend) and an HTTP status. The message never contains a card number or CVV.
 */
public abstract class BusinessException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    protected BusinessException(String code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
