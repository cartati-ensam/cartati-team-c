package com.cartati.card.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardStatus;

public interface CardRepository extends JpaRepository<Card, UUID> {

    boolean existsByPanHash(String panHash);

    /**
     * Loads a card to change it: locks its row (SELECT ... FOR UPDATE) and increments its version at once.
     * Two changes of the same card then run one after the other, and every change gets a new version,
     * which card.status.changed sends as its "sequence" (also for a limits change, which does not touch
     * the cards row itself).
     */
    @Lock(LockModeType.PESSIMISTIC_FORCE_INCREMENT)
    @Query("SELECT c FROM Card c WHERE c.id = :id")
    Optional<Card> findForChangeById(@Param("id") UUID id);

    /**
     * Locks a card's row (SELECT ... FOR UPDATE) WITHOUT changing its version: used to create a virtual card
     * from it (CFL-126). Two requests with the same Idempotency-Key then run one after the other, and the
     * second one finds the card created by the first.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Card c WHERE c.id = :id")
    Optional<Card> lockById(@Param("id") UUID id);

    /** The card check: one lookup on the UNIQUE index of pan_hash, never a decryption. */
    Optional<Card> findByPanHash(String panHash);

    List<Card> findByHolderIdOrderByCreatedAtDesc(UUID holderId);

    /** The cards of one page of the agent's search, in one query. */
    List<Card> findByHolderIdInOrderByCreatedAtDesc(Collection<UUID> holderIds);

    long countByCreatedAtGreaterThanEqual(Instant from);

    long countByStatus(CardStatus status);
}
