package com.cartati.issuer.authorization.service;

import java.security.SecureRandom;

import org.springframework.stereotype.Component;

/**
 * The authorization code given with an approved payment (e.g. K7Q2ZP).
 * 6 characters, capital letters and digits, drawn with SecureRandom (not guessable).
 * Stored in authorizations.authorization_code and given back to a duplicate request.
 */
@Component
public class AuthorizationCodeGenerator {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final int LENGTH = 6;

    private final SecureRandom random = new SecureRandom();

    public String next() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
