package com.cartati.card.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.CardHolder;

public interface CardHolderRepository extends JpaRepository<CardHolder, UUID> {

    boolean existsByUserId(UUID userId);
}
