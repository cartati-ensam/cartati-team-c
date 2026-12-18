package com.cartati.issuer.reconciliation.dto;

import java.util.UUID;

import com.cartati.issuer.reconciliation.domain.RecordType;

/**
 * One movement of the clearing file. Matched with the issuer's operations on (operationId, type).
 * maskedPan is left out on purpose: no card number at all in this module, not even masked.
 */
public record ClearingLine(
        UUID transactionId,
        UUID operationId,
        RecordType type,
        Long amountMinor) {
}
