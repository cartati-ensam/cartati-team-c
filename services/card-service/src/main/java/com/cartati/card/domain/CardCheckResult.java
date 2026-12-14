package com.cartati.card.domain;

/**
 * Why a card can or cannot pay (contracts/issuer-card.yaml, CardCheckResult).
 * Only card-service decides these; issuer-auth-service maps them to the refusal code it sends to the switch.
 * The checks run in this order and the first failure is returned.
 */
public enum CardCheckResult {
    OK,
    UNKNOWN_CARD,
    BLOCKED,
    OPPOSED,
    CLOSED,
    EXPIRED,
    EXPIRY_MISMATCH,
    CVV_MISMATCH,
    // virtual-card rules: checked from CFL-128 (Sprint 2), once virtual cards can be issued
    VIRTUAL_EXPIRED,
    VIRTUAL_ALREADY_USED,
    VIRTUAL_AMOUNT_EXCEEDED,
    VIRTUAL_WRONG_MERCHANT
}
