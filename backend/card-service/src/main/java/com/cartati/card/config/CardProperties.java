package com.cartati.card.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of card issuance, under {@code cartati.card} in application.yml.
 * The two keys come from environment variables (CARD_PAN_KEY, CARD_HMAC_KEY), never from git.
 * The service refuses to start if they are missing or too short.
 *
 * @param bin                first 6 digits of every card number: the switch routes on it
 * @param validityYears      a new card expires this many years after issue
 * @param panEncryptionKey   Base64 AES-256 key (32 bytes) that encrypts the card number
 * @param hmacKey            Base64 key (at least 32 bytes) for pan_hash and cvv_hmac
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card")
public record CardProperties(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "must be 6 digits") String bin,
        @Min(1) @Max(10) int validityYears,
        @NotBlank(message = "set the CARD_PAN_KEY environment variable (Base64, 32 bytes)") String panEncryptionKey,
        @NotBlank(message = "set the CARD_HMAC_KEY environment variable (Base64, at least 32 bytes)") String hmacKey) {
    @Override
    public String toString() {
        return "CardProperties[bin=" + bin + ", validityYears=" + validityYears
            + ", panEncryptionKey=***, hmacKey=***]";
    }
}
