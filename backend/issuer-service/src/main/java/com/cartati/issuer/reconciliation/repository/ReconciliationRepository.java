package com.cartati.issuer.reconciliation.repository;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.cartati.issuer.reconciliation.domain.RecordType;
import com.cartati.issuer.reconciliation.domain.RefusalReason;
import com.cartati.issuer.reconciliation.dto.ReconciliationReport.Discrepancy;
import com.cartati.issuer.reconciliation.dto.ReconciliationReport.DiscrepancyStatus;
import com.cartati.issuer.reconciliation.dto.ReconciliationReport.Kind;
import com.cartati.issuer.reconciliation.dto.ReconciliationReport.Status;

/**
 * The tables of the reconciliation (migrations V100 and V101). Plain SQL, no JPA entity: thousands of lines are
 * inserted in batches and compared by the database, never changed one by one.
 */
@Repository
public class ReconciliationRepository {

    private static final int BATCH_SIZE = 500;

    /** One line to compare, from the clearing file or from the issuer. */
    public record OperationRow(UUID transactionId, UUID operationId, RecordType type, long amountCents) {
    }

    /** The run of one day, without its lines. */
    public record RunRow(UUID id, Status status, int matchedCount, int mismatchCount) {
    }

    private final JdbcTemplate jdbc;

    public ReconciliationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isCompleted(LocalDate day) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM recon_runs WHERE run_date = ? AND status = 'COMPLETED')",
                Boolean.class, day));
    }

    /**
     * Takes the run of the day: creates it, or takes a FAILED one again. Empty when the day is COMPLETED.
     * The row stays locked until the end of the transaction: the same event handled twice at the same time
     * waits here, then finds the day COMPLETED.
     */
    public Optional<UUID> takeRun(LocalDate day) {
        return jdbc.queryForList("""
                INSERT INTO recon_runs (run_date, status) VALUES (?, 'RUNNING')
                ON CONFLICT (run_date) DO UPDATE SET status = 'RUNNING' WHERE recon_runs.status <> 'COMPLETED'
                RETURNING id
                """, UUID.class, day).stream().findFirst();
    }

    public void complete(UUID runId, int matched, int mismatched) {
        jdbc.update("UPDATE recon_runs SET status = 'COMPLETED', matched_count = ?, mismatch_count = ? WHERE id = ?",
                matched, mismatched, runId);
    }

    /** Leaves a trace of the failure. A COMPLETED day is never changed. */
    public void fail(LocalDate day) {
        jdbc.update("""
                INSERT INTO recon_runs (run_date, status) VALUES (?, 'FAILED')
                ON CONFLICT (run_date) DO UPDATE SET status = 'FAILED' WHERE recon_runs.status <> 'COMPLETED'
                """, day);
    }

    public void saveClearingRecords(UUID runId, List<OperationRow> rows) {
        insert("clearing_records", runId, rows);
    }

    public void saveIssuerRecords(UUID runId, List<OperationRow> rows) {
        insert("issuer_records", runId, rows);
    }

    /** How many operations of the run are on both sides, on (operation_id, record_type), with the same amount. */
    public int countMatched(UUID runId) {
        return jdbc.queryForObject("""
                SELECT count(*)
                FROM clearing_records c
                JOIN issuer_records i ON i.run_id = c.run_id
                                     AND i.operation_id = c.operation_id AND i.record_type = c.record_type
                WHERE c.run_id = ? AND c.amount_cents = i.amount_cents
                """, Integer.class, runId);
    }

    /**
     * Writes the report of the run (CFL-117): one OPEN discrepancy per operation missing on one side, or present
     * on both with different amounts. FULL JOIN keeps the operations of both sides; a missing side is NULL.
     *
     * @return the number of discrepancies written
     */
    public int saveDiscrepancies(UUID runId) {
        return jdbc.update("""
                INSERT INTO discrepancies (run_id, transaction_id, operation_id, record_type, kind,
                                           clearing_amount_cents, issuer_amount_cents)
                SELECT COALESCE(c.run_id, i.run_id),
                       COALESCE(c.transaction_id, i.transaction_id),
                       COALESCE(c.operation_id, i.operation_id),
                       COALESCE(c.record_type, i.record_type),
                       CASE WHEN c.id IS NULL THEN 'MISSING_AT_CLEARING'
                            WHEN i.id IS NULL THEN 'MISSING_AT_ISSUER'
                            ELSE 'AMOUNT_MISMATCH' END,
                       c.amount_cents,
                       i.amount_cents
                FROM (SELECT * FROM clearing_records WHERE run_id = ?) c
                FULL JOIN (SELECT * FROM issuer_records WHERE run_id = ?) i
                       ON i.operation_id = c.operation_id AND i.record_type = c.record_type
                WHERE c.amount_cents IS DISTINCT FROM i.amount_cents
                """, runId, runId);
    }

    /**
     * Adds to the report why these captures were refused (CFL-160), by transactionId.
     *
     * @return how many of them are in the report
     */
    public int saveRefusalReasons(UUID runId, Map<UUID, RefusalReason> refusals) {
        int[][] updated = jdbc.batchUpdate("""
                UPDATE discrepancies SET refusal_reason = ?
                WHERE run_id = ? AND operation_id = ? AND record_type = 'CAPTURE'
                """, refusals.entrySet(), BATCH_SIZE, (statement, refusal) -> {
                    statement.setString(1, refusal.getValue().name());
                    statement.setObject(2, runId);
                    statement.setObject(3, refusal.getKey());
                });
        return Arrays.stream(updated).flatMapToInt(Arrays::stream).sum();
    }

    public Optional<RunRow> findRun(LocalDate day) {
        return jdbc.query("SELECT id, status, matched_count, mismatch_count FROM recon_runs WHERE run_date = ?",
                (row, n) -> new RunRow(row.getObject("id", UUID.class), Status.valueOf(row.getString("status")),
                        row.getInt("matched_count"), row.getInt("mismatch_count")),
                day).stream().findFirst();
    }

    /** The report of the run, always in the same order. */
    public List<Discrepancy> findDiscrepancies(UUID runId) {
        return jdbc.query("""
                SELECT transaction_id, operation_id, record_type, kind,
                       clearing_amount_cents, issuer_amount_cents, refusal_reason, status
                FROM discrepancies WHERE run_id = ? ORDER BY kind, operation_id, record_type
                """,
                (row, n) -> new Discrepancy(row.getObject("transaction_id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        RecordType.valueOf(row.getString("record_type")), Kind.valueOf(row.getString("kind")),
                        row.getObject("clearing_amount_cents", Long.class),   // null when missing on this side
                        row.getObject("issuer_amount_cents", Long.class),
                        refusalReason(row.getString("refusal_reason")),
                        DiscrepancyStatus.valueOf(row.getString("status"))),
                runId);
    }

    private static RefusalReason refusalReason(String stored) {
        return stored == null ? null : RefusalReason.valueOf(stored);
    }

    /** Remembers a consumed event (processed_events is shared with the authorization module). */
    public void recordEvent(UUID eventId) {
        jdbc.update("INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING", eventId);
    }

    /** {@code table} is one of the two constants above, never an outside value. */
    private void insert(String table, UUID runId, List<OperationRow> rows) {
        jdbc.batchUpdate("INSERT INTO " + table
                        + " (run_id, transaction_id, operation_id, record_type, amount_cents) VALUES (?, ?, ?, ?, ?)",
                rows, BATCH_SIZE, (statement, row) -> {
                    statement.setObject(1, runId);
                    statement.setObject(2, row.transactionId());
                    statement.setObject(3, row.operationId());
                    statement.setString(4, row.type().name());
                    statement.setLong(5, row.amountCents());
                });
    }
}
