package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

import com.cartati.card.domain.CardStatus;

/** A card that cannot go into the wallet, or a token module that does not answer (CFL-133). */
public class WalletRefusedException extends BusinessException {

    private WalletRefusedException(String code, HttpStatus status, String message) {
        super(code, status, message);
    }

    public static WalletRefusedException virtualCard() {
        return new WalletRefusedException("VALIDATION_ERROR", HttpStatus.BAD_REQUEST,
                "Une carte virtuelle ne peut pas être ajoutée au portefeuille");
    }

    public static WalletRefusedException notActive(CardStatus status) {
        return new WalletRefusedException("CARD_NOT_ACTIVE", HttpStatus.CONFLICT,
                "La carte n'est pas active (" + status + ")");
    }

    public static WalletRefusedException expired() {
        return new WalletRefusedException("CARD_NOT_ACTIVE", HttpStatus.CONFLICT, "La carte est expirée");
    }

    public static WalletRefusedException tokenServiceUnavailable() {
        return new WalletRefusedException("TOKEN_SERVICE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                "Le service de jetons ne répond pas, réessayez plus tard");
    }
}
