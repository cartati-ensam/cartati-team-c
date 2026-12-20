package com.cartati.card.dto;

import java.util.UUID;

/**
 * POST /api/cards/{id}/close (CFL-123). Body optional.
 *
 * @param targetAccountId current account of the same holder that receives the balance; absent = cash at the counter
 */
public record ClosePrepaidCardRequest(UUID targetAccountId) {
}
