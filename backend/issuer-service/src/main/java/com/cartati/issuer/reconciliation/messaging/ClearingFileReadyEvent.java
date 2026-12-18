package com.cartati.issuer.reconciliation.messaging;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The event clearing.file.ready published by switch-service
 * (contracts/events/clearing.file.ready.schema.json). Only a notification: the file itself is downloaded.
 *
 * @param downloadPath path on switch-service, never a full URL
 * @param sha256       hash of the exact bytes of the file, lower-case hex
 */
public record ClearingFileReadyEvent(
        UUID eventId,
        String eventType,
        String schemaVersion,
        Instant occurredAt,
        String fileId,
        LocalDate businessDate,
        String downloadPath,
        Integer transactionCount,
        Long totalAmountMinor,
        String currency,
        String sha256) {

    /** Exchange of the clearing module of switch-service (topic, durable). */
    public static final String EXCHANGE = "clearing";
    /** Routing key, and the eventType of every message. */
    public static final String TYPE = "clearing.file.ready";
    /** The queue of issuer-service: {@code <consumer>.<event>}. */
    public static final String QUEUE = "issuer-service." + TYPE;
    /** Where a message goes after its 3 attempts (exchange cartati.dlx, routing key = this name). */
    public static final String DEAD_LETTER_QUEUE = QUEUE + ".dlq";
}
