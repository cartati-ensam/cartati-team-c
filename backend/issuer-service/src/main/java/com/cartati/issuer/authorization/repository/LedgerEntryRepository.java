package com.cartati.issuer.authorization.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.LedgerEntry;

/** The ledger (ledger_entries): lines are inserted, never updated nor deleted. */
public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {
}
