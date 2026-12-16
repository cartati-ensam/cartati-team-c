package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One status change of a card: who, when, from what to what. Never updated, only inserted. */
@Entity
@Table(name = "card_status_history")
public class CardStatusHistory {

    @Id
    private UUID id;

    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", updatable = false)
    private CardStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, updatable = false)
    private CardStatus toStatus;

    @Column(name = "actor", nullable = false, updatable = false)
    private String actor;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CardStatusHistory() {
        // for JPA
    }

    public CardStatusHistory(UUID cardId, CardStatus fromStatus, CardStatus toStatus, String actor, Instant now) {
        this.id = UUID.randomUUID();
        this.cardId = cardId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.actor = actor;
        this.createdAt = now;
    }

    public CardStatus getFromStatus() {
        return fromStatus;
    }

    public CardStatus getToStatus() {
        return toStatus;
    }

    public String getActor() {
        return actor;
    }
}
