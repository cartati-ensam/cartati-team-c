package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.service.PrepaidClosureService;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Answer of POST /api/cards/{id}/close (CFL-123): the closed card (masked number only) and what the bank paid out.
 *
 * @param payout TRANSFER (to targetAccountId) or CASH (at the counter)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PrepaidClosureResponse(CardResponse card, long paidOutMinor, String payout, UUID targetAccountId,
                                     Instant closedAt) {

    public static PrepaidClosureResponse from(PrepaidClosureService.Closure closure) {
        return new PrepaidClosureResponse(CardResponse.from(closure.card()), closure.payout().paidOutMinor(),
                closure.payout().payout(), closure.payout().targetAccountId(), closure.payout().closedAt());
    }
}
