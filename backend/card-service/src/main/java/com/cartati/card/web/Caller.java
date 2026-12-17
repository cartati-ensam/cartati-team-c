package com.cartati.card.web;

import java.util.UUID;

import com.cartati.card.exception.UnauthenticatedException;

/**
 * The calling user, from the X-User-Id header. The gateway removes any X-User-Id sent by the client and sets
 * it from the "sub" of the verified JWT (CFL-59), so the value can be trusted behind the gateway.
 */
public final class Caller {

    public static final String USER_ID_HEADER = "X-User-Id";

    private Caller() {
    }

    /** @throws UnauthenticatedException if the header is missing or is not a UUID */
    public static UUID userId(String header) {
        if (header == null || header.isBlank()) {
            throw new UnauthenticatedException();
        }
        try {
            return UUID.fromString(header.trim());
        } catch (IllegalArgumentException e) {
            throw new UnauthenticatedException();
        }
    }
}
