package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** A query parameter is out of range or badly formatted (page, size, month). */
public class InvalidQueryException extends BusinessException {

    public InvalidQueryException(String message) {
        super("VALIDATION_ERROR", HttpStatus.BAD_REQUEST, message);
    }
}
