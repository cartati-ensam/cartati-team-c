package com.cartati.card.exception;

import org.springframework.http.HttpStatus;

import com.cartati.card.domain.CardStatus;

/** A status change the rules forbid, e.g. unblocking an opposed card (opposition is final). */
public class CardStatusChangeForbiddenException extends BusinessException {

    public CardStatusChangeForbiddenException(CardStatus from, CardStatus to) {
        super("CARD_STATUS_CHANGE_FORBIDDEN", HttpStatus.CONFLICT,
                "Changement de statut interdit : " + from + " vers " + to);
    }
}
