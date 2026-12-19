package com.cartati.issuer.reconciliation.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.cartati.issuer.reconciliation.domain.RecordType;

/**
 * The tables of the reconciliation (migration V100). Plain SQL, no JPA entity: thousands of lines are
 * inserted in batches and compared by the database, never changed one by one.
 */
@Repository
public class ReconciliationRepository {

    private static final int BATCH_SIZE = 500;

    /** One line to compare, from the clearing file or from the issuer. */
    public record OperationRow(UUID transactionId, UUID operationId, RecordType type, long amountCents) {
    }

    /** matched: same operation, same amount. mismatched: missing on one side, or another amount. */
    public record MatchCounts(int matched, int mismatched) {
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

    public void complete(UUID runId, MatchCounts counts) {
        jdbc.update("UPDATE recon_runs SET status = 'COMPLETED', matched_count = ?, mismatch_count = ? WHERE id = ?",
                counts.matched(), counts.mismatched(), runId);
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

    /** Compares the two sides of a run on (operation_id, record_type). */
    public MatchCounts match(UUID runId) {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE c.amount_cents = i.amount_cents) AS matched,
                       count(*) FILTER (WHERE c.amount_cents IS DISTINCT FROM i.amount_cents) AS mismatched
                FROM (SELECT * FROM clearing_records WHERE run_id = ?) c
                FULL JOIN (SELECT * FROM issuer_records WHERE run_id = ?) i
                       ON i.operation_id = c.operation_id AND i.record_type = c.record_type
                """, (row, n) -> new MatchCounts(row.getInt("matched"), row.getInt("mismatched")), runId, runId);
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
