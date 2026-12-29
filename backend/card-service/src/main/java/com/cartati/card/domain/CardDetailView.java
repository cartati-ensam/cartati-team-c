package com.cartati.card.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One display of a card's full details to its holder (CFL-167): which card, to whom, when. Only inserted. */
@Entity
@Table(name = "card_detail_views")
public class CardDetailView {

    @Id
    private UUID id;

    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;

    @Column(name = "viewed_by", nullable = false, updatable = false)
    private UUID viewedBy;

    @Column(name = "viewed_at", nullable = false, updatable = false)
    private Instant viewedAt;

    protected CardDetailView() {
        // for JPA
    }

    public CardDetailView(UUID cardId, UUID viewedBy, Instant now) {
        this.id = UUID.randomUUID();
        this.cardId = cardId;
        this.viewedBy = viewedBy;
        this.viewedAt = now;
    }
}
