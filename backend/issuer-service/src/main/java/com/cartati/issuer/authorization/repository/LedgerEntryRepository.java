package com.cartati.issuer.authorization.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.LedgerEntryType;

/** The ledger (ledger_entries): lines are inserted, never updated nor deleted. */
public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    /** One line at most: UNIQUE (operation_id, entry_type). */
    Optional<LedgerEntry> findByOperationIdAndEntryType(UUID operationId, LedgerEntryType entryType);

    /** What was already given back of a payment, in cents (CFL-110): the sum of its REFUND lines, 0 if none. */
    @Query("""
            SELECT COALESCE(SUM(e.amountCents), 0) FROM LedgerEntry e
            WHERE e.transactionId = :transactionId
              AND e.entryType = com.cartati.issuer.authorization.domain.LedgerEntryType.REFUND
            """)
    long sumRefunded(@Param("transactionId") UUID transactionId);
}
