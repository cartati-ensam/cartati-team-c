package com.cartati.issuer.authorization.exception;

/**
 * A message that does not follow its event schema. Retrying it would give the same result:
 * it goes straight to the dead-letter queue (see RabbitConfig). The message names the field, never a value.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String reason) {
        super(reason);
    }
}
