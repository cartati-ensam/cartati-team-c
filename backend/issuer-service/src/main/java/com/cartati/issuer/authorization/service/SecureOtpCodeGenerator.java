package com.cartati.issuer.authorization.service;

import java.security.SecureRandom;

import org.springframework.stereotype.Component;

/**
 * The real generator: SecureRandom, not guessable (java.util.Random is predictable).
 * Every value from 000000 to 999999 has the same chance.
 */
@Component
public class SecureOtpCodeGenerator implements OtpCodeGenerator {

    private static final int POSSIBLE_CODES = 1_000_000;   // 6 digits

    private final SecureRandom random = new SecureRandom();

    @Override
    public String next() {
        return String.format("%06d", random.nextInt(POSSIBLE_CODES));
    }
}
