package com.cartati.card.service;

/**
 * Luhn checksum (ISO/IEC 7812): the last digit of a card number is computed from the others,
 * so a typing mistake is detected before any call to the bank.
 */
public final class Luhn {

    private Luhn() {
    }

    /** True when the whole number (check digit included) passes the Luhn test. */
    public static boolean isValid(String number) {
        if (number == null || !number.matches("[0-9]{2,19}")) {
            return false;
        }
        String payload = number.substring(0, number.length() - 1);
        return checkDigit(payload) == number.charAt(number.length() - 1) - '0';
    }

    /** The digit to append to {@code payload} so that the result passes the Luhn test. */
    public static int checkDigit(String payload) {
        if (payload == null || !payload.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException("payload must be 1 to 18 digits");
        }
        int sum = 0;
        boolean doubleIt = true;   // starting from the right, every second digit is doubled
        for (int i = payload.length() - 1; i >= 0; i--) {
            int digit = payload.charAt(i) - '0';
            if (doubleIt) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleIt = !doubleIt;
        }
        return (10 - sum % 10) % 10;
    }
}
