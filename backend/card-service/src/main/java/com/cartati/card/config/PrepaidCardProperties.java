package com.cartati.card.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import com.cartati.card.domain.KycLevel;

/**
 * Settings of prepaid cards (CFL-120), under {@code cartati.card.prepaid} in application.yml. Cents.
 *
 * @param bin                       first 6 digits of every prepaid card: its own range, so the switch can route it
 *                                  (497011, agreed with P3 Azar for CFL-125)
 * @param anonymousMaxBalanceMinor  maximum balance of a card whose holder is not identified
 * @param verifiedMaxBalanceMinor   maximum balance of a card whose holder's identity was checked
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card.prepaid")
public record PrepaidCardProperties(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "must be 6 digits") String bin,
        @Positive long anonymousMaxBalanceMinor,
        @Positive long verifiedMaxBalanceMinor) {

    public long maxBalanceMinor(KycLevel level) {
        return level == KycLevel.VERIFIED ? verifiedMaxBalanceMinor : anonymousMaxBalanceMinor;
    }
}
