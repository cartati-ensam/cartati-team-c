package com.cartati.issuer.authorization.dto;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What issuer-service sends to card-service, POST /internal/v1/cards/verify
 * (contracts/issuer-card.yaml, CardVerificationRequest). Our own copy: services share
 * the contract, never Java classes.
 * Holds the full PAN and the CVV: never log this object, never store it.
 * An absent CVV (WALLET_QR) is not sent at all: card-service then does not check it.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CardVerificationRequest(UUID transactionId, String pan, String expiry, String cvv,
                                      AuthorizationRequest.Channel channel, Long amountMinor,
                                      String merchantId) {

    /** The card part of the switch's request, forwarded unchanged. The OTP is NOT sent. */
    public static CardVerificationRequest from(AuthorizationRequest request) {
        return new CardVerificationRequest(request.transactionId(), request.pan(), request.expiry(),
                request.cvv(), request.channel(), request.amountMinor(), request.merchantId());
    }

    /** No PAN, no CVV: this is what ends up in any log or exception message. */
    @Override
    public String toString() {
        return "CardVerificationRequest[transactionId=" + transactionId + ", channel=" + channel
                + ", amountMinor=" + amountMinor + "]";
    }
}
