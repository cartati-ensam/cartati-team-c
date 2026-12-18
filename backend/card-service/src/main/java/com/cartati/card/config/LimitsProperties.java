package com.cartati.card.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Card limits, under {@code cartati.card.limits} in application.yml. All amounts in cents.
 * card-service only stores the limits; issuer-service applies them during a payment.
 * The min and max are the bounds a holder may choose between (CFL-155); the app shows them on its sliders.
 *
 * @param defaultDailyMinor   daily limit given to every new card
 * @param defaultMonthlyMinor monthly limit given to every new card
 * @param minDailyMinor       lowest daily limit a holder can set
 * @param minMonthlyMinor     lowest monthly limit a holder can set
 * @param maxDailyMinor       highest daily limit a holder can set
 * @param maxMonthlyMinor     highest monthly limit a holder can set
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card.limits")
public record LimitsProperties(
        @Positive long defaultDailyMinor,
        @Positive long defaultMonthlyMinor,
        @Positive long minDailyMinor,
        @Positive long minMonthlyMinor,
        @Positive long maxDailyMinor,
        @Positive long maxMonthlyMinor) {
}
