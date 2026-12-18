package com.cartati.issuer.authorization.dto;

import java.util.UUID;

/**
 * GET /api/issuer/cards/{cardId}/usage (CFL-156, ISS-05): what the card spent, in cents, the same figures
 * the issuer compares with the daily and monthly limits (approved payments, UTC days).
 */
public record CardUsageResponse(UUID cardId, long spentTodayMinor, long spentThisMonthMinor) {
}
