package com.cartati.issuer.reconciliation.exception;

/**
 * The clearing file, or the event that announces it, is truncated, changed or breaks its contract:
 * nothing of it is reconciled.
 * The message names the broken rule.
 */
public class InvalidClearingFileException extends RuntimeException {

    public InvalidClearingFileException(String reason) {
        super(reason);
    }
}
