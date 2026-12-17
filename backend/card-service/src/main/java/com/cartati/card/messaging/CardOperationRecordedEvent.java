package com.cartati.card.messaging;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.OperationStatus;
import com.cartati.card.domain.OperationType;

/**
 * Event card.operation.recorded v1.x, consumed by card-service (contracts/events/card.operation.recorded.schema.json).
 * Producer: issuer-service, module authorization (P5 Btissam). Never carries a PAN, CVV or OTP.
 * Unknown fields are ignored (a compatible 1.x version may add some).
 */
public record CardOperationRecordedEvent(
        UUID eventId,
        String eventType,
        String schemaVersion,
        Instant occurredAt,
        UUID operationId,
        UUID transactionId,
        OperationType type,
        UUID cardId,
        OperationStatus status,
        String refusalCode,
        Long amountMinor,
        String currency,
        String merchantId,
        Long balanceAfterMinor) {

    public static final String TYPE = "card.operation.recorded";

    /** Exchange of the issuing bank's events (topic, durable), declared by its producer. */
    public static final String EXCHANGE = "issuer";

    /** Queue of card-service for this event: {@code <consumer-service>.<routing-key>}. */
    public static final String QUEUE = "card-service." + TYPE;
}
