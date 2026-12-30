package com.cartati.card.dto;

import java.util.UUID;

/**
 * CFL-167: the full details of a card, for its holder only, after the right e-code. Sent with
 * "Cache-Control: no-store". Never logged: toString hides the number and the CVV.
 *
 * @param expiry       MM/YY, as printed on a card
 * @param cvv          null only when it cannot be found (cvv_hmac made with another key)
 * @param cvvAvailable false in that case: the app shows « CVV indisponible »
 */
public record CardDetailsResponse(UUID cardId, String pan, String expiry, String cvv, boolean cvvAvailable,
                                  String holderName) {

    @Override
    public String toString() {
        return "CardDetailsResponse[cardId=" + cardId + ", pan=****, cvv=***]";
    }
}
