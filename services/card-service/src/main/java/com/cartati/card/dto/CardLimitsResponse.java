package com.cartati.card.dto;

import java.util.UUID;

import com.cartati.card.domain.CardLimits;

/** The limits of a card, in cents. */
public record CardLimitsResponse(UUID cardId, long dailyLimitMinor, long monthlyLimitMinor) {

    public static CardLimitsResponse from(CardLimits limits) {
        return new CardLimitsResponse(limits.getCardId(), limits.getDailyLimitMinor(), limits.getMonthlyLimitMinor());
    }
}
