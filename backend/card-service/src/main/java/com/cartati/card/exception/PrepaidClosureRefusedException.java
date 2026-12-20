package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

/** A prepaid card that cannot be closed now (CFL-123). The card is NOT closed when it is thrown. */
public class PrepaidClosureRefusedException extends BusinessException {

    private PrepaidClosureRefusedException(String code, HttpStatus status, String message) {
        super(code, status, message);
    }

    public static PrepaidClosureRefusedException notPrepaid() {
        return new PrepaidClosureRefusedException("CARD_NOT_PREPAID", HttpStatus.UNPROCESSABLE_ENTITY,
                "Seule une carte prépayée se clôture avec remboursement du solde");
    }

    public static PrepaidClosureRefusedException targetIsTheSameAccount() {
        return new PrepaidClosureRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "Le compte qui reçoit le solde doit être un compte courant, pas le compte de la carte");
    }

    /** issuer-service 409: a payment is not captured yet. The agent retries later. */
    public static PrepaidClosureRefusedException holdPending() {
        return new PrepaidClosureRefusedException("HOLD_PENDING", HttpStatus.CONFLICT,
                "Un paiement n'est pas encore débité sur cette carte : réessayez plus tard");
    }

    /** issuer-service 400, 404 or 422: its code is kept (ACCOUNT_NOT_PREPAID, NOT_FOUND...). */
    public static PrepaidClosureRefusedException refusedByIssuer(HttpStatus status, String code) {
        return new PrepaidClosureRefusedException(code != null ? code : "CLOSURE_REFUSED", status,
                "La banque a refusé la clôture du compte prépayé");
    }

    /** issuer-service did not answer in time, or failed: nothing is closed. */
    public static PrepaidClosureRefusedException issuerUnavailable() {
        return new PrepaidClosureRefusedException("ISSUER_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                "La banque ne répond pas : la carte n'est pas clôturée, réessayez");
    }
}
