package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** A card issuance request that breaks a product rule (CFL-120). Always 400 VALIDATION_ERROR, nothing created. */
public class InvalidIssueRequestException extends BusinessException {

    private InvalidIssueRequestException(String message) {
        super("VALIDATION_ERROR", HttpStatus.BAD_REQUEST, message);
    }

    public static InvalidIssueRequestException virtualNotHere() {
        return new InvalidIssueRequestException("Une carte virtuelle se crée avec POST /api/cards/virtual");
    }

    public static InvalidIssueRequestException kycLevelRequired() {
        return new InvalidIssueRequestException("kycLevel obligatoire pour une carte prépayée (ANONYMOUS ou VERIFIED)");
    }

    public static InvalidIssueRequestException kycLevelOnlyForPrepaid() {
        return new InvalidIssueRequestException("kycLevel seulement pour une carte prépayée");
    }
}
