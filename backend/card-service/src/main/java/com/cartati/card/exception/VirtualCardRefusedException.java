package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

import com.cartati.card.domain.CardStatus;

/** A virtual card that cannot be created (CFL-126). Nothing is created when it is thrown. */
public class VirtualCardRefusedException extends BusinessException {

    private VirtualCardRefusedException(String code, HttpStatus status, String message) {
        super(code, status, message);
    }

    public static VirtualCardRefusedException missingIdempotencyKey() {
        return new VirtualCardRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "En-tête Idempotency-Key obligatoire (un UUID)");
    }

    public static VirtualCardRefusedException idempotencyKeyReused() {
        return new VirtualCardRefusedException("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT,
                "Cette Idempotency-Key a déjà servi pour une autre demande");
    }

    public static VirtualCardRefusedException validityOutOfBounds(int maxHours) {
        return new VirtualCardRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "Durée de validité hors bornes : entre 1 et " + maxHours + " heures");
    }

    public static VirtualCardRefusedException amountAboveDailyLimit(long dailyLimitMinor) {
        return new VirtualCardRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "Montant maximum au-dessus du plafond journalier de la carte (" + Amounts.mad(dailyLimitMinor) + ")");
    }

    public static VirtualCardRefusedException parentIsVirtual() {
        return new VirtualCardRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "Une carte virtuelle ne peut pas servir à en créer une autre");
    }

    public static VirtualCardRefusedException parentNotActive(CardStatus status) {
        return new VirtualCardRefusedException("CARD_NOT_ACTIVE", HttpStatus.CONFLICT,
                "La carte d'origine n'est pas active (" + status + ")");
    }

    public static VirtualCardRefusedException parentExpired() {
        return new VirtualCardRefusedException("CARD_NOT_ACTIVE", HttpStatus.CONFLICT,
                "La carte d'origine est expirée");
    }
}
