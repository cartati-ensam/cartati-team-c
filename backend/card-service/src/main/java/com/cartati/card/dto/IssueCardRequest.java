package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

import com.cartati.card.domain.KycLevel;
import com.cartati.card.domain.ProductType;

/**
 * Issue a CLASSIC or PREPAID card (CFL-120). A VIRTUAL card has its own endpoint (POST /api/cards/virtual).
 *
 * @param holderId          the cardholder (card_holders.id)
 * @param accountId         the issuer account the card will debit (issuer_db.accounts.id, owned by issuer-service).
 *                          For a PREPAID card: a PREPAID account, created first with POST /api/issuer/accounts
 * @param productType       CLASSIC (default when absent) or PREPAID
 * @param kycLevel          PREPAID only, required: decides the maximum balance
 * @param dailyLimitMinor   optional starting daily limit, within the bounds (default otherwise)
 * @param monthlyLimitMinor optional starting monthly limit, within the bounds (default otherwise)
 */
public record IssueCardRequest(@NotNull UUID holderId, @NotNull UUID accountId, ProductType productType,
                               KycLevel kycLevel, Long dailyLimitMinor, Long monthlyLimitMinor) {

    public ProductType productTypeOrDefault() {
        return productType == null ? ProductType.CLASSIC : productType;
    }
}
