package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.VirtualCard;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Answer of POST /api/cards/virtual.
 * <ul>
 *   <li>201, first call: the card, its rules, and the full number and CVV. The ONLY time they leave
 *       card-service: not stored in clear, never readable again. Sent with Cache-Control: no-store.</li>
 *   <li>200, same Idempotency-Key again: the same card and rules, WITHOUT pan and cvv.</li>
 * </ul>
 * Never log this object.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record VirtualCardResponse(CardResponse card, Rules rules, String pan, String cvv) {

    /** The 3 rules fixed at creation. merchantId is absent when the card works everywhere. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Rules(UUID parentCardId, boolean singleUse, long maxAmountMinor, String merchantId,
                        Instant validUntil) {

        public static Rules from(VirtualCard virtual) {
            return new Rules(virtual.getParentCardId(), virtual.isSingleUse(), virtual.getMaxAmountMinor(),
                    virtual.getMerchantId(), virtual.getValidUntil());
        }
    }

    @Override
    public String toString() {
        return "VirtualCardResponse[card=" + card + ", rules=" + rules + "]";   // no pan, no cvv
    }
}
