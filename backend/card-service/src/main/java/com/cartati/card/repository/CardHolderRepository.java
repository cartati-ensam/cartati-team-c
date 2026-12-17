package com.cartati.card.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.CardHolder;

public interface CardHolderRepository extends JpaRepository<CardHolder, UUID> {

    boolean existsByUserId(UUID userId);

    /** user_id is UNIQUE: a user is the holder of at most one cardholder record. */
    Optional<CardHolder> findByUserId(UUID userId);
}
