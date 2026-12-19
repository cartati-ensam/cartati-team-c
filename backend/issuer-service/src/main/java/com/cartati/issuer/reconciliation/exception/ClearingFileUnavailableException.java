package com.cartati.issuer.reconciliation.exception;

/**
 * The clearing file could not be downloaded (switch-service stopped, timeout, HTTP error).
 * Trying again later can work.
 */
public class ClearingFileUnavailableException extends RuntimeException {

    public ClearingFileUnavailableException(String reason) {
        super(reason);
    }
}
