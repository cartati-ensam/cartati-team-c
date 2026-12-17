package com.cartati.card.dto;

import java.util.List;

/**
 * One operation and the other lines of the same payment (same transactionId): for a payment, its reversal
 * or its refunds; for a refund, the payment it refunds. Empty for a top-up.
 */
public record OperationDetailResponse(OperationResponse operation, List<OperationResponse> related) {
}
