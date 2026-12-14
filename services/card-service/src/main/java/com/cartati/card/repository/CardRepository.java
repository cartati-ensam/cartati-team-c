package com.cartati.card.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.Card;

public interface CardRepository extends JpaRepository<Card, UUID> {

    boolean existsByPanHash(String panHash);

    /** The card check: one lookup on the UNIQUE index of pan_hash, never a decryption. */
    Optional<Card> findByPanHash(String panHash);

    List<Card> findByHolderIdOrderByCreatedAtDesc(UUID holderId);
}
