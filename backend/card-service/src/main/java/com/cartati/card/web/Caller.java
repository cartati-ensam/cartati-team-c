package com.cartati.card.web;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.cartati.card.exception.UnauthenticatedException;
import com.cartati.card.service.CallerIdentity;

/**
 * Reads the caller from the headers the gateway sets. The gateway removes any X-User-Id or X-User-Roles sent
 * by the client and sets them from the verified JWT (CFL-59): "sub" and "roles". Behind the gateway the values
 * can be trusted. card-service is never exposed directly.
 */
public final class Caller {

    public static final String USER_ID_HEADER = "X-User-Id";
    /** Comma-separated roles, e.g. "AGENT" or "CLIENT". Missing: the caller is treated as a CLIENT. */
    public static final String ROLES_HEADER = "X-User-Roles";

    private Caller() {
    }

    /** @throws UnauthenticatedException if X-User-Id is missing or is not a UUID */
    public static CallerIdentity from(String userIdHeader, String rolesHeader) {
        return new CallerIdentity(userId(userIdHeader), roles(rolesHeader));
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

    static Set<String> roles(String header) {
        if (header == null || header.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(header.split(","))
                .map(role -> role.trim().toUpperCase(Locale.ROOT))
                .map(role -> role.startsWith("ROLE_") ? role.substring(5) : role)
                .filter(role -> !role.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
