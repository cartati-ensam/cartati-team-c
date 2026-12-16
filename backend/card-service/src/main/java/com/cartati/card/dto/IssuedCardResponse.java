package com.cartati.card.dto;

/**
 * Answer of the issuance only, like the letter that comes with a new card: the ONLY time the full
 * number and the CVV leave card-service. They are not stored in clear and can never be read again.
 * Sent with Cache-Control: no-store. Never log this object.
 */
public record IssuedCardResponse(CardResponse card, String pan, String cvv) {

    @Override
    public String toString() {
        return "IssuedCardResponse[card=" + card + "]";   // no pan, no cvv
    }
}
