package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

import com.cartati.card.domain.CardStatus;

/**
 * Refusals around the e-code and the display of a card's details (CFL-167). A wrong e-code is a 422, never a
 * 401: the app treats a 401 as "session expired" and would log the holder out. The message never contains the
 * e-code, the card number or the CVV.
 */
public class ECodeException extends BusinessException {

    private ECodeException(String code, HttpStatus status, String message) {
        super(code, status, message);
    }

    public static ECodeException badFormat() {
        return new ECodeException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST, "L'e-code doit contenir 6 chiffres");
    }

    public static ECodeException tooSimple() {
        return new ECodeException("ECODE_TOO_SIMPLE", HttpStatus.BAD_REQUEST,
                "E-code trop simple : évitez les chiffres identiques ou qui se suivent");
    }

    public static ECodeException notSet() {
        return new ECodeException("ECODE_NOT_SET", HttpStatus.CONFLICT, "Créez d'abord votre e-code");
    }

    public static ECodeException alreadySet() {
        return new ECodeException("ECODE_ALREADY_SET", HttpStatus.CONFLICT,
                "Vous avez déjà un e-code. Oublié ? Demandez sa réinitialisation à votre agence");
    }

    public static ECodeException invalid(int remainingAttempts) {
        return new ECodeException("ECODE_INVALID", HttpStatus.UNPROCESSABLE_ENTITY,
                "E-code incorrect : " + remainingAttempts + " essai(s) restant(s)");
    }

    public static ECodeException locked() {
        return new ECodeException("ECODE_LOCKED", HttpStatus.LOCKED,
                "E-code bloqué après 5 essais incorrects : demandez sa réinitialisation à votre agence");
    }

    public static ECodeException cardNotActive(CardStatus status) {
        return new ECodeException("CARD_NOT_ACTIVE", HttpStatus.CONFLICT,
                "Les données d'une carte " + status + " ne sont plus affichées");
    }
}
