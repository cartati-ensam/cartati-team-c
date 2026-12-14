package com.cartati.card.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Card limits, under {@code cartati.card.limits} in application.yml. All amounts in cents.
 * card-service only stores the limits; issuer-auth-service applies them during a payment.
 *
 * @param defaultDailyMinor   daily limit given to every new card
 * @param defaultMonthlyMinor monthly limit given to every new card
 * @param maxDailyMinor       highest daily limit a holder can set
 * @param maxMonthlyMinor     highest monthly limit a holder can set
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card.limits")
public record LimitsProperties(
        @Positive long defaultDailyMinor,
        @Positive long defaultMonthlyMinor,
        @Positive long maxDailyMinor,
        @Positive long maxMonthlyMinor) {
}
