package com.cartati.issuer.authorization.config;

import java.time.Duration;
import java.util.Base64;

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
 * @param encryptionKey AES-256 key used to keep the code encrypted until the cardholder reads it in the app
 *                    (CFL-84). Read from the environment variable OTP_ENCRYPTION_KEY: 32 random bytes in
 *                    Base64. A separate key from the HMAC one: each key has one job.
 * @param ttl         how long a code stays valid (3 minutes, like the countdown of the two screens)
 * @param maxAttempts wrong codes allowed before the refusal OTP_INVALIDE. At most 3:
 *                    otp_challenges.attempts is CHECK (attempts BETWEEN 0 AND 3)
 */
@Validated
@ConfigurationProperties(prefix = "cartati.otp")
public record OtpProperties(
        @NotBlank @Size(min = 32) String secret,
        @NotBlank String encryptionKey,
        @NotNull @DurationMin(seconds = 1) @DefaultValue("3m") Duration ttl,
        @Min(1) @Max(3) @DefaultValue("3") int maxAttempts) {

    private static final int KEY_BYTES = 32;

    /** AES-256 needs exactly 32 bytes: a wrong key stops the service at startup, without printing it. */
    public OtpProperties {
        if (encryptionKey != null && !encryptionKey.isBlank() && decodedLength(encryptionKey) != KEY_BYTES) {
            throw new IllegalArgumentException(
                    "cartati.otp.encryption-key must be " + KEY_BYTES + " random bytes in Base64");
        }
    }

    /** The AES key itself. */
    public byte[] encryptionKeyBytes() {
        return Base64.getDecoder().decode(encryptionKey);
    }

    private static int decodedLength(String base64) {
        try {
            return Base64.getDecoder().decode(base64).length;
        } catch (IllegalArgumentException e) {
            return -1;   // not Base64
        }
    }

    /** Never the keys: these properties may end up in a log or an error message. */
    @Override
    public String toString() {
        return "OtpProperties[secret=***, encryptionKey=***, ttl=" + ttl + ", maxAttempts=" + maxAttempts + "]";
    }
}
