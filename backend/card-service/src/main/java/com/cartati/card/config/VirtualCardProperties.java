package com.cartati.card.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of temporary virtual cards (CFL-126), under {@code cartati.card.virtual} in application.yml.
 *
 * @param bin              first 6 digits of every virtual card: its own range, so the switch can route it
 *                         (497012, agreed with P3 Azar for CFL-125)
 * @param maxValidityHours the longest validity a holder may choose ("quelques heures", cahier §4)
 * @param expiryPollMs     how often the expiry job closes the virtual cards whose validity is over
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card.virtual")
public record VirtualCardProperties(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "must be 6 digits") String bin,
        @Min(1) @Max(72) int maxValidityHours,
        @Min(1000) long expiryPollMs) {
}
