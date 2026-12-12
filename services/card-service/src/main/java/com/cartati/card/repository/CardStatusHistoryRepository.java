package com.cartati.card.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.CardStatusHistory;

public interface CardStatusHistoryRepository extends JpaRepository<CardStatusHistory, UUID> {

    List<CardStatusHistory> findByCardIdOrderByCreatedAtAsc(UUID cardId);
}
