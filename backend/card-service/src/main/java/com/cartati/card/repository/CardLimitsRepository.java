package com.cartati.card.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.card.domain.CardLimits;

public interface CardLimitsRepository extends JpaRepository<CardLimits, UUID> {
}
