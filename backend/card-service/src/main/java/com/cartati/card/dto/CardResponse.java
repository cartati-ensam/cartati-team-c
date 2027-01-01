package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;
import com.cartati.card.domain.VirtualCard;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A card as every read endpoint returns it: masked number only, never the full number or the CVV.
 * The last five fields are the rules of a VIRTUAL card (CFL-126), absent for the other products.
 * merchantId is also absent when the virtual card works everywhere.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CardResponse(UUID id, UUID holderId, ProductType productType, String maskedPan,
                           int expiryMonth, int expiryYear, CardStatus status, UUID accountId,
                           Instant createdAt, Long maxAmountMinor, Boolean singleUse, Boolean used,
                           String merchantId, Instant validUntil) {

    public static CardResponse from(Card card) {
        return from(card, null);
    }

    /** @param virtual the rules of a virtual card, or null for another product */
    public static CardResponse from(Card card, VirtualCard virtual) {
        return new CardResponse(card.getId(), card.getHolderId(), card.getProductType(), card.getPanMasked(),
                card.getExpiryMonth(), card.getExpiryYear(), card.getStatus(), card.getAccountId(),
                card.getCreatedAt(),
                virtual == null ? null : virtual.getMaxAmountMinor(),
                virtual == null ? null : virtual.isSingleUse(),
                virtual == null ? null : virtual.getUsedAt() != null,
                virtual == null ? null : virtual.getMerchantId(),
                virtual == null ? null : virtual.getValidUntil());
    }
}
