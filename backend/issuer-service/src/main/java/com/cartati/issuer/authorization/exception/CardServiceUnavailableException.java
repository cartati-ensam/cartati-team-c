package com.cartati.issuer.authorization.exception;

/**
 * card-service could not give a usable answer: no answer in time, connection refused,
 * HTTP error or unreadable body. The payment is then refused with BANQUE_INDISPONIBLE:
 * a payment is never accepted because the card check could not be done.
 * The message holds only the kind of failure, never request data.
 */
public class CardServiceUnavailableException extends RuntimeException {

    public CardServiceUnavailableException(String reason) {
        super("card-service indisponible : " + reason);
    }
}
