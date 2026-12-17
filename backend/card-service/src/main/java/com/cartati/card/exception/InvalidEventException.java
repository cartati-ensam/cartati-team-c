package com.cartati.card.exception;

/**
 * A consumed event breaks its contract or points to an unknown card. It will never succeed, so the listener
 * rejects it without requeue: after the retries it goes to the dead-letter queue, to inspect by hand.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }
}
