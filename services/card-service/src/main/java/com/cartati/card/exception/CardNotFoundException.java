package com.cartati.card.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;

public class CardNotFoundException extends BusinessException {

    public CardNotFoundException(UUID id) {
        super("CARD_NOT_FOUND", HttpStatus.NOT_FOUND, "Carte introuvable : " + id);
    }
}
