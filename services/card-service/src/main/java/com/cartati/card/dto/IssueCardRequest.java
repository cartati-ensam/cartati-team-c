package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/**
 * Issue a CLASSIC card. Prepaid and virtual cards have their own tickets.
 *
 * @param holderId  the cardholder (card_holders.id)
 * @param accountId the issuer account the card will debit (issuer_db.accounts.id, owned by issuer-auth-service)
 */
public record IssueCardRequest(@NotNull UUID holderId, @NotNull UUID accountId) {
}
