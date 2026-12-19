package com.cartati.card.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Answer of the issuance only, like the letter that comes with a new card: the ONLY time the full
 * number and the CVV leave card-service. They are not stored in clear and can never be read again.
 * Sent with Cache-Control: no-store. Never log this object.
 *
 * <p>CFL-120: when an AGENT or ADMIN issues the card, pan and cvv are absent: staff never sees them.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IssuedCardResponse(CardResponse card, String pan, String cvv) {

    /** The same card without its secrets: what an AGENT or ADMIN receives. */
    public IssuedCardResponse withoutSecrets() {
        return new IssuedCardResponse(card, null, null);
    }

    @Override
    public String toString() {
        return "IssuedCardResponse[card=" + card + "]";   // no pan, no cvv
    }
}
