package com.cartati.card.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.VirtualCard;

public interface VirtualCardRepository extends JpaRepository<VirtualCard, UUID> {

    /** The card already created with this Idempotency-Key, if any (UNIQUE index). */
    Optional<VirtualCard> findByIdempotencyKey(UUID idempotencyKey);

    /** Virtual cards whose validity is over but whose card is still in one of {@code statuses}. */
    @Query("""
            SELECT v.cardId FROM VirtualCard v, Card c
            WHERE c.id = v.cardId AND v.validUntil <= :now AND c.status IN :statuses
            ORDER BY v.validUntil
            """)
    List<UUID> findExpiredCardIds(@Param("now") Instant now, @Param("statuses") Collection<CardStatus> statuses);

    /** The virtual cards created from one card: closed with it when a prepaid card is closed (CFL-123). */
    @Query("SELECT v.cardId FROM VirtualCard v WHERE v.parentCardId = :parentCardId")
    List<UUID> findCardIdsByParentCardId(@Param("parentCardId") UUID parentCardId);
}
