package com.cartati.card.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Answer of the issuance, like the letter that comes with a new card. The number is stored encrypted and the CVV
 * is never stored (it is derived again from the number and expiry): after this, only the card's own holder can see
 * them again, with his e-code (CFL-167, POST /api/cards/{id}/details).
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
