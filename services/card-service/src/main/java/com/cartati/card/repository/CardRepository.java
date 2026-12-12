package com.cartati.card.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.Card;

public interface CardRepository extends JpaRepository<Card, UUID> {

    boolean existsByPanHash(String panHash);

    List<Card> findByHolderIdOrderByCreatedAtDesc(UUID holderId);
}
