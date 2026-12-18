package com.cartati.issuer.authorization.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * The event card.status.changed published by card-service (contracts/events/card.status.changed.schema.json).
 * It carries the FULL current state of a card, never a difference. issuer-service keeps only the limits
 * (card_snapshots). The status is NOT used to decide a payment: card-service is asked live for that.
 * Never a card number in it.
 *
 * @param sequence         cards.version after the change: an older sequence is ignored
 * @param maxBalanceMinor  PREPAID only, else null
 */
public record CardStatusChangedEvent(
        UUID eventId,
        String eventType,
        String schemaVersion,
        Instant occurredAt,
        UUID cardId,
        Long sequence,
        UUID accountId,
        String productType,
        String status,
        String reason,
        Long dailyLimitMinor,
        Long monthlyLimitMinor,
        Long maxBalanceMinor) {

    /** Exchange of card-service (topic, durable). */
    public static final String EXCHANGE = "cards";
    /** Routing key, and the eventType of every message. */
    public static final String TYPE = "card.status.changed";
    /** The queue of issuer-service: {@code <consumer>.<event>}. */
    public static final String QUEUE = "issuer-service." + TYPE;
    /** Where a message goes after it failed (exchange cartati.dlx, routing key = this name). */
    public static final String DEAD_LETTER_QUEUE = QUEUE + ".dlq";
}
