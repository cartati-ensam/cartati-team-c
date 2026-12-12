package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;

/** A card as every read endpoint returns it: masked number only, never the full number or the CVV. */
public record CardResponse(UUID id, UUID holderId, ProductType productType, String maskedPan,
                           int expiryMonth, int expiryYear, CardStatus status, UUID accountId,
                           Instant createdAt) {

    public static CardResponse from(Card card) {
        return new CardResponse(card.getId(), card.getHolderId(), card.getProductType(), card.getPanMasked(),
                card.getExpiryMonth(), card.getExpiryYear(), card.getStatus(), card.getAccountId(),
                card.getCreatedAt());
    }
}
