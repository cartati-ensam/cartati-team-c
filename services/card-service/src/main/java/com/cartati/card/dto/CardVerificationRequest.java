package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * What issuer-auth-service sends to check a card (contracts/issuer-card.yaml, CardVerificationRequest).
 * Holds the full PAN and the CVV: never log this object, never store it.
 *
 * @param transactionId the payment's id, for logs and tracing only
 * @param pan           full card number, turned into pan_hash to find the card
 * @param expiry        MM/YY as typed by the customer
 * @param cvv           optional: absent means "not checked" (WALLET_QR payment)
 * @param channel       where the payment comes from
 * @param amountMinor   amount in cents (used by the virtual-card rules)
 * @param merchantId    merchant (used by the virtual-card rules)
 */
public record CardVerificationRequest(
        @NotNull UUID transactionId,
        @NotNull @Pattern(regexp = "^[0-9]{13,19}$", message = "must be 13 to 19 digits") String pan,
        @NotNull @Pattern(regexp = "^(0[1-9]|1[0-2])/[0-9]{2}$", message = "must be MM/YY") String expiry,
        @Pattern(regexp = "^[0-9]{3}$", message = "must be 3 digits") String cvv,
        Channel channel,
        @NotNull @Min(1) Long amountMinor,
        @Size(max = 64) String merchantId) {

    public enum Channel { ECOMMERCE, TERMINAL, WALLET_QR }

    /** No PAN, no CVV: this is what ends up in any log or exception message. */
    @Override
    public String toString() {
        return "CardVerificationRequest[transactionId=" + transactionId + ", channel=" + channel
                + ", amountMinor=" + amountMinor + "]";
    }
}
