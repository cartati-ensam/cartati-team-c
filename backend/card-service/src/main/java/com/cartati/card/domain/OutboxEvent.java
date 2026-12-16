package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * An event waiting to be sent to RabbitMQ (transactional outbox).
 * Written in the SAME database transaction as the change it describes, then sent by OutboxRelay:
 * a change can never be saved while its event is lost, or the other way round.
 * The id is the event's eventId.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    private UUID id;

    /** The routing key, e.g. card.status.changed. */
    @Column(name = "event_type", nullable = false, updatable = false)
    private String eventType;

    /** The JSON message, exactly as it will be sent. Never contains a card number or CVV. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, updatable = false)
    private String payload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    protected OutboxEvent() {
        // for JPA
    }

    public OutboxEvent(UUID id, String eventType, String payload, Instant now) {
        this.id = id;
        this.eventType = eventType;
        this.payload = payload;
        this.createdAt = now;
    }

    public void markPublished(Instant now) {
        this.publishedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }
}
