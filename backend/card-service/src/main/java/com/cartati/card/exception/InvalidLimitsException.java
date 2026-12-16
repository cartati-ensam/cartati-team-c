package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** Limits that cannot be accepted: daily above monthly (LIMITS_INVALID) or above the ceiling (LIMIT_TOO_HIGH). */
public class InvalidLimitsException extends BusinessException {

    private InvalidLimitsException(String code, String message) {
        super(code, HttpStatus.BAD_REQUEST, message);
    }

    public static InvalidLimitsException dailyAboveMonthly() {
        return new InvalidLimitsException("LIMITS_INVALID",
                "Le plafond journalier ne peut pas dépasser le plafond mensuel");
    }

    public static InvalidLimitsException tooHigh(String which, long maxMinor) {
        return new InvalidLimitsException("LIMIT_TOO_HIGH",
                "Plafond " + which + " trop élevé : maximum " + maxMinor + " centimes");
    }
}
