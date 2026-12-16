package com.cartati.issuer.authorization.domain;

/**
 * Why a payment was refused (only when status = REFUSEE).
 * Exactly the 9 values of contracts/common/common.yaml (RefusalCode), and of the
 * database check chk_authorizations_refusal_code_values (V3). Never invent another one.
 */
public enum RefusalCode {
    SOLDE_INSUFFISANT,      // not enough money on the account (rule 4)
    CARTE_BLOQUEE,          // card blocked, opposed or closed (card-service)
    CARTE_EXPIREE,          // expiry passed or wrong (card-service)
    PLAFOND_DEPASSE,        // daily or monthly limit reached (rule 3)
    OTP_INVALIDE,           // wrong or expired one-time code (CFL-81)
    SUSPICION_FRAUDE,       // decided by the switch only, never by the issuer
    BANQUE_INDISPONIBLE,    // card-service did not answer in 500 ms
    CARTE_INCONNUE,         // no card with this number (card-service)
    CVV_INVALIDE            // the CVV does not match the card (card-service)
}
