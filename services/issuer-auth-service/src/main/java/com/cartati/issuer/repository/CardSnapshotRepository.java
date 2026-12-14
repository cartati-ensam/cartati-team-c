package com.cartati.issuer.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.domain.CardSnapshot;

/** The limits of a card, keyed by cardId (rule 3). */
public interface CardSnapshotRepository extends JpaRepository<CardSnapshot, UUID> {
}
