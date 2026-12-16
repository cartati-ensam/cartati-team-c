package com.cartati.issuer.authorization.dto;

/**
 * Why a card can or cannot pay, as decided by card-service
 * (contracts/issuer-card.yaml, CardCheckResult). Only OK lets the payment go on;
 * every other value becomes a refusal code (see CardCheckMapper).
 */
public enum CardCheckResult {
    OK,                         // the card can pay: go on with limits and balance
    UNKNOWN_CARD,               // no card with this number
    BLOCKED,                    // blocked by the holder (lost, temporary)
    OPPOSED,                    // opposition (stolen, fraud): final
    CLOSED,                     // closed card
    EXPIRED,                    // the expiry date has passed
    EXPIRY_MISMATCH,            // the expiry sent is not the card's
    CVV_MISMATCH,               // wrong CVV
    VIRTUAL_EXPIRED,            // virtual card past its end date
    VIRTUAL_ALREADY_USED,       // single-use virtual card already used
    VIRTUAL_AMOUNT_EXCEEDED,    // amount above the virtual card's maximum
    VIRTUAL_WRONG_MERCHANT      // virtual card locked to another merchant
}
