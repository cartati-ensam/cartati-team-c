package com.cartati.card.service;

import java.security.SecureRandom;

import org.springframework.stereotype.Component;

/** Generates card numbers (BIN + random digits + Luhn check digit) and masked numbers. The CVV is derived: CardCrypto. */
@Component
public class CardNumberGenerator {

    static final int PAN_LENGTH = 16;

    private final SecureRandom random = new SecureRandom();

    /** A 16-digit number that starts with {@code bin} and passes the Luhn test. */
    public String generatePan(String bin) {
        StringBuilder payload = new StringBuilder(bin);
        while (payload.length() < PAN_LENGTH - 1) {
            payload.append(random.nextInt(10));
        }
        return payload.toString() + Luhn.checkDigit(payload.toString());
    }

    /** 497010******1234: first 6 and last 4 digits only. The only form allowed outside card_db. */
    public static String mask(String pan) {
        return pan.substring(0, 6) + "*".repeat(pan.length() - 10) + pan.substring(pan.length() - 4);
    }
}
