package com.cartati.card.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;

public class CardHolderAlreadyExistsException extends BusinessException {

    public CardHolderAlreadyExistsException(UUID userId) {
        super("CARDHOLDER_ALREADY_EXISTS", HttpStatus.CONFLICT, "Cet utilisateur est déjà porteur : " + userId);
    }
}
