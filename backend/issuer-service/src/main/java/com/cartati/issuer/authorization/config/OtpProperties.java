package com.cartati.issuer.authorization.config;

import java.time.Duration;

import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The one-time code of online payments (keys cartati.otp.* of application.yml, CFL-81).
 *
 * Checked at startup: a missing or short key, a zero validity or more than 3 attempts
 * stop the service with a clear message, instead of failing at the first payment.
 *
 * @param secret      HMAC key used to hash the codes. Read from the environment variable
 *                    OTP_HMAC_SECRET, never written in the code. 32 characters minimum.
 * @param ttl         how long a code stays valid (5 minutes)
 * @param maxAttempts wrong codes allowed before the refusal OTP_INVALIDE. At most 3:
 *                    otp_challenges.attempts is CHECK (attempts BETWEEN 0 AND 3)
 */
@Validated
@ConfigurationProperties(prefix = "cartati.otp")
public record OtpProperties(
        @NotBlank @Size(min = 32) String secret,
        @NotNull @DurationMin(seconds = 1) @DefaultValue("5m") Duration ttl,
        @Min(1) @Max(3) @DefaultValue("3") int maxAttempts) {

    /** Never the key: these properties may end up in a log or an error message. */
    @Override
    public String toString() {
        return "OtpProperties[secret=***, ttl=" + ttl + ", maxAttempts=" + maxAttempts + "]";
    }
}
