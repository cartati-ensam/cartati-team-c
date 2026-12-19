package com.cartati.issuer.authorization.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.LedgerEntryType;

/** The ledger (ledger_entries): lines are inserted, never updated nor deleted. */
public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    /** One line at most: UNIQUE (operation_id, entry_type). */
    Optional<LedgerEntry> findByOperationIdAndEntryType(UUID operationId, LedgerEntryType entryType);
}
