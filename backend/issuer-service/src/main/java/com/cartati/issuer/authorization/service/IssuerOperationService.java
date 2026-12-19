package com.cartati.issuer.authorization.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Read-only view of the ledger for the reconciliation module (CFL-116): the operations that really moved
 * money, without exposing the ledger's entity nor repository (ADR-0004).
 *
 * <ul>
 *   <li>PAYMENT: a DEBIT that was not reversed.</li>
 *   <li>REFUND: money given back by a merchant.</li>
 *   <li>Left out: a reversed payment (nothing to pay) and top-ups (never in the clearing file).</li>
 * </ul>
 */
@Service
public class IssuerOperationService {

    public enum Kind {
        PAYMENT, REFUND
    }

    /** operationId = transactionId for a PAYMENT, refundId for a REFUND. Amount in cents, always positive. */
    public record IssuerOperation(UUID transactionId, UUID operationId, Kind kind, long amountMinor) {
    }

    private static final String FIND = """
            SELECT e.transaction_id, e.operation_id, e.entry_type, e.amount_cents
            FROM ledger_entries e
            WHERE (e.entry_type = 'REFUND'
                   OR (e.entry_type = 'DEBIT' AND NOT EXISTS (
                        SELECT 1 FROM ledger_entries r
                        WHERE r.operation_id = e.operation_id AND r.entry_type = 'REVERSAL')))
              AND ((e.created_at >= ? AND e.created_at < ?) OR e.operation_id = ANY (?))
            """;

    private final JdbcTemplate jdbc;

    public IssuerOperationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The operations of the day (UTC), plus those of {@code operationIds} whatever their day: a payment
     * authorized at 23:59 is debited here that day, but captured and cleared the next one.
     * Each operation is returned once.
     */
    public List<IssuerOperation> findByDayOrOperationIds(LocalDate day, Collection<UUID> operationIds) {
        return jdbc.query(FIND,
                statement -> {
                    statement.setObject(1, day.atStartOfDay().atOffset(ZoneOffset.UTC));
                    statement.setObject(2, day.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
                    // one array parameter: no limit on the number of ids, unlike IN (?, ?, ...)
                    statement.setArray(3, statement.getConnection().createArrayOf("uuid", operationIds.toArray()));
                },
                (row, i) -> new IssuerOperation(
                        row.getObject("transaction_id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        "REFUND".equals(row.getString("entry_type")) ? Kind.REFUND : Kind.PAYMENT,
                        row.getLong("amount_cents")));
    }
}
