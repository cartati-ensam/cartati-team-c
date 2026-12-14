package com.cartati.issuer.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.domain.Authorization;

/**
 * Decisions, keyed by transactionId.
 * findById(transactionId) answers "did I already decide this payment?" (duplicate request).
 */
public interface AuthorizationRepository extends JpaRepository<Authorization, UUID> {
}
