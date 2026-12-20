package com.cartati.issuer.authorization.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/**
 * POST /internal/v1/accounts/{accountId}/close, sent by card-service (CFL-123).
 *
 * @param cardId          the prepaid card being closed, for the record and the logs
 * @param targetAccountId current account of the same holder that receives the balance; absent = cash at the counter
 */
public record CloseAccountRequest(@NotNull UUID cardId, UUID targetAccountId) {
}
