package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.CardTransaction;
import com.cartati.card.domain.OperationStatus;
import com.cartati.card.domain.OperationType;

/**
 * One line of the card history. Masked number only. merchantId is shown as is: the event carries no
 * merchant name (decided for CFL-77, no contract change).
 */
public record OperationResponse(UUID operationId, OperationType type, UUID transactionId, UUID cardId,
                                String maskedPan, OperationStatus status, String refusalCode, long amountMinor,
                                String currency, String merchantId, Long balanceAfterMinor, Instant occurredAt) {

    public static OperationResponse from(CardTransaction t, String maskedPan) {
        return new OperationResponse(t.getOperationId(), t.getType(), t.getTransactionId(), t.getCardId(),
                maskedPan, t.getStatus(), t.getRefusalCode(), t.getAmountCents(), t.getCurrency(),
                t.getMerchantId(), t.getBalanceAfterCents(), t.getOccurredAt());
    }
}
