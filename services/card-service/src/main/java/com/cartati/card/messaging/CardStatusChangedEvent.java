package com.cartati.card.messaging;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The message card.status.changed, exactly as in
 * cartati-platform/contracts/events/card.status.changed.schema.json (v1.0).
 * Always the full current state of the card, never a diff. Never the card number.
 *
 * @param sequence        cards.version after the change: the consumer ignores an older sequence
 * @param reason          optional, why the status changed
 * @param maxBalanceMinor PREPAID only (Sprint 2): absent for the other cards
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CardStatusChangedEvent(
        UUID eventId,
        String eventType,
        String schemaVersion,
        Instant occurredAt,
        UUID cardId,
        long sequence,
        UUID accountId,
        ProductType productType,
        CardStatus status,
        String reason,
        long dailyLimitMinor,
        long monthlyLimitMinor,
        Long maxBalanceMinor) {

    public static final String TYPE = "card.status.changed";
    public static final String SCHEMA_VERSION = "1.0";
}
