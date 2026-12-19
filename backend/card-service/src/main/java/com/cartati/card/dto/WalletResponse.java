package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The card is in the wallet (CFL-133). The token replaces the card number in the QR code; it is not a secret on its
 * own (each QR also needs a cryptogram signed with the deviceId). Never the card number.
 */
public record WalletResponse(UUID cardId, String maskedPan, String token, Instant expiresAt) {
}
