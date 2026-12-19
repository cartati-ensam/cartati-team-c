package com.cartati.issuer.authorization.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.Topup;

/** Top-ups of prepaid cards (CFL-121), keyed by their Idempotency-Key: inserted, never updated nor deleted. */
public interface TopupRepository extends JpaRepository<Topup, UUID> {
}
