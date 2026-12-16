package com.cartati.card.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * New limits of a card, in cents. 0 is allowed (no payment at all).
 * The daily limit cannot exceed the monthly one, and neither can exceed the configured ceiling.
 */
public record UpdateLimitsRequest(@NotNull @PositiveOrZero Long dailyLimitMinor,
                                  @NotNull @PositiveOrZero Long monthlyLimitMinor) {
}
