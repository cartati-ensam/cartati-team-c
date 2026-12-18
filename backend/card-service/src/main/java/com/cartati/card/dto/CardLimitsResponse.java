package com.cartati.card.dto;

import java.util.UUID;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.domain.CardLimits;

/**
 * The limits of a card, in cents, and the bounds the holder may choose between (CFL-155).
 */
public record CardLimitsResponse(UUID cardId, long dailyLimitMinor, long monthlyLimitMinor, Bounds bounds) {

    /** The range accepted by PUT /api/cards/{id}/limits, in cents, bounds included. */
    public record Bounds(long dailyMinMinor, long dailyMaxMinor, long monthlyMinMinor, long monthlyMaxMinor) {
    }

    public static CardLimitsResponse from(CardLimits limits, LimitsProperties properties) {
        return new CardLimitsResponse(limits.getCardId(), limits.getDailyLimitMinor(), limits.getMonthlyLimitMinor(),
                new Bounds(properties.minDailyMinor(), properties.maxDailyMinor(),
                        properties.minMonthlyMinor(), properties.maxMonthlyMinor()));
    }
}
