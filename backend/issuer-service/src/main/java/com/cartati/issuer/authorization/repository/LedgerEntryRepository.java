package com.cartati.issuer.authorization.repository;

import java.time.Instant;
import java.util.List;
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

    /**
     * The payments approved before this time whose money is still reserved (CFL-159), oldest first: not cancelled,
     * not captured, not refunded. No lock: check each one again under its own lock.
     */
    @Query("""
            SELECT d.transactionId FROM LedgerEntry d
            JOIN Authorization a ON a.transactionId = d.transactionId
            WHERE d.entryType = com.cartati.issuer.authorization.domain.LedgerEntryType.DEBIT
              AND d.createdAt < :limit
              AND a.status = com.cartati.issuer.authorization.domain.AuthorizationStatus.AUTORISEE
              AND NOT EXISTS (SELECT 1 FROM LedgerEntry o
                              WHERE o.transactionId = d.transactionId
                                AND o.entryType IN (
                                    com.cartati.issuer.authorization.domain.LedgerEntryType.CAPTURE,
                                    com.cartati.issuer.authorization.domain.LedgerEntryType.REFUND))
            ORDER BY d.createdAt
            """)
    List<UUID> findReservedBefore(@Param("limit") Instant limit);
}
