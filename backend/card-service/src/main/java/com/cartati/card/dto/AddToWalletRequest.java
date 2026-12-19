package com.cartati.card.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * POST /api/cards/{id}/wallet (CFL-133).
 *
 * @param deviceId a random secret made by the phone (at least 32 characters, base64url): it is the HMAC key of every
 *                 QR cryptogram, so it must be unguessable. Passed once to fraud-service, never stored nor logged here.
 */
public record AddToWalletRequest(
        @NotNull @Pattern(regexp = "^[A-Za-z0-9_-]{32,128}$", message = "32 à 128 caractères base64url") String deviceId) {

    @Override
    public String toString() {
        return "AddToWalletRequest[deviceId=****]";
    }
}
