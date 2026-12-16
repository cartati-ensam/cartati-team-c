package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * What the switch sends to POST /api/issuer/authorizations
 * (contracts/switch-issuer.yaml, AuthorizationRequest).
 * Holds the full PAN, the CVV and the OTP: never log the fields, never store them.
 *
 * @param transactionId   created by acquirer-service, unchanged end to end; the idempotency key
 * @param amountMinor     amount in cents (20000 = 200,00 MAD)
 * @param currency        ISO code, 3 capital letters (MAD)
 * @param pan             full card number, only forwarded to card-service
 * @param expiry          MM/YY as typed by the customer
 * @param cvv             optional: absent for a WALLET_QR payment
 * @param otp             optional: the one-time code of an online payment (CFL-81)
 * @param channel         where the payment comes from
 * @param merchantId      the merchant; max 64 like authorizations.merchant_id
 * @param merchantCountry optional, 2 capital letters
 * @param requestedAt     when the switch sent the request
 */
public record AuthorizationRequest(
        @NotNull UUID transactionId,
        @NotNull @Min(1) Long amountMinor,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$", message = "must be 3 capital letters") String currency,
        @NotNull @Pattern(regexp = "^[0-9]{13,19}$", message = "must be 13 to 19 digits") String pan,
        @NotNull @Pattern(regexp = "^(0[1-9]|1[0-2])/[0-9]{2}$", message = "must be MM/YY") String expiry,
        @Pattern(regexp = "^[0-9]{3}$", message = "must be 3 digits") String cvv,
        @Pattern(regexp = "^[0-9]{6}$", message = "must be 6 digits") String otp,
        Channel channel,
        @NotBlank @Size(max = 64) String merchantId,
        @Pattern(regexp = "^[A-Z]{2}$", message = "must be 2 capital letters") String merchantCountry,
        @NotNull Instant requestedAt) {

    public enum Channel { ECOMMERCE, TERMINAL, WALLET_QR }

    /** No PAN, no CVV, no OTP: this is what ends up in any log or exception message. */
    @Override
    public String toString() {
        return "AuthorizationRequest[transactionId=" + transactionId + ", amountMinor=" + amountMinor
                + ", currency=" + currency + ", channel=" + channel + ", merchantId=" + merchantId + "]";
    }
}
