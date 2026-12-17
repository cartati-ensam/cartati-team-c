package com.cartati.card.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;

public class CardHolderNotFoundException extends BusinessException {

    public CardHolderNotFoundException(UUID id) {
        this("Porteur introuvable : " + id);
    }

    private CardHolderNotFoundException(String message) {
        super("CARDHOLDER_NOT_FOUND", HttpStatus.NOT_FOUND, message);
    }

    /** The logged-in user has no cardholder record (an agent or an admin, for example). */
    public static CardHolderNotFoundException forUser(UUID userId) {
        return new CardHolderNotFoundException("Aucun porteur pour l'utilisateur " + userId);
    }
}
