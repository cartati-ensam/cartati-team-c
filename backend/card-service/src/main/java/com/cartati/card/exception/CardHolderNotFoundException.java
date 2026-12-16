package com.cartati.card.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;

public class CardHolderNotFoundException extends BusinessException {

    public CardHolderNotFoundException(UUID id) {
        super("CARDHOLDER_NOT_FOUND", HttpStatus.NOT_FOUND, "Porteur introuvable : " + id);
    }
}
