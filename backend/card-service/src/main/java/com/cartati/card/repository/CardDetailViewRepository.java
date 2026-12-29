package com.cartati.card.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.CardDetailView;

public interface CardDetailViewRepository extends JpaRepository<CardDetailView, UUID> {

    long countByCardId(UUID cardId);
}
