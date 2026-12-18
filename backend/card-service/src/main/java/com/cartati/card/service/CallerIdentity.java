package com.cartati.card.service;

import java.util.Set;
import java.util.UUID;

/**
 * Who is calling: the user id and roles the gateway took from the verified JWT (X-User-Id, X-User-Roles).
 *
 * @param roles upper case, without "ROLE_"; empty when the gateway sent no roles (treated as a CLIENT)
 */
public record CallerIdentity(UUID userId, Set<String> roles) {

    public static final String AGENT = "AGENT";
    public static final String ADMIN = "ADMIN";

    public CallerIdentity {
        roles = Set.copyOf(roles);
    }

    /** A bank agent or an admin: may see and manage any cardholder. */
    public boolean isStaff() {
        return roles.contains(AGENT) || roles.contains(ADMIN);
    }
}
