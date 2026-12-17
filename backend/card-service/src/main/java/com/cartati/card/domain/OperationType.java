package com.cartati.card.domain;

/** Kind of a line of the card history (event card.operation.recorded, field "type"). */
public enum OperationType {
    AUTHORIZATION,
    REVERSAL,
    REFUND,
    TOPUP
}
