package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/**
 * Limits that cannot be accepted, always 400:
 * outside the bounds (VALIDATION_ERROR, CFL-155) or daily above monthly (LIMITS_INVALID).
 */
public class InvalidLimitsException extends BusinessException {

    private InvalidLimitsException(String code, String message) {
        super(code, HttpStatus.BAD_REQUEST, message);
    }

    public static InvalidLimitsException dailyAboveMonthly() {
        return new InvalidLimitsException("LIMITS_INVALID",
                "Le plafond journalier ne peut pas dépasser le plafond mensuel");
    }

    public static InvalidLimitsException outOfBounds(String which, long minMinor, long maxMinor) {
        return new InvalidLimitsException("VALIDATION_ERROR",
                "Plafond " + which + " hors bornes : entre " + Amounts.mad(minMinor) + " et " + Amounts.mad(maxMinor));
    }
}
