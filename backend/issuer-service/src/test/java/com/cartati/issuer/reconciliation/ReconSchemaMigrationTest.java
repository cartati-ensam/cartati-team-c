package com.cartati.issuer.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.reconciliation.domain.RefusalReason;

/**
 * Checks the reconciliation module's migrations (V100, moved from recon_db V2, CFL-38; V101, CFL-160) on a real
 * PostgreSQL: every table exists and the constraints that protect the report really work.
 * Each test runs in a transaction that is rolled back, so tests don't see each other's rows.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Transactional
class ReconSchemaMigrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDate DAY = LocalDate.of(2027, 1, 15);

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void v100_and_v101_are_applied() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version IN ('100', '101') AND success", Integer.class);
        assertThat(applied).isEqualTo(2);
    }

    @Test
    void all_tables_exist() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class);
        assertThat(tables).contains(
                "recon_runs", "clearing_records", "issuer_records", "discrepancies", "processed_events");
    }

    @Test
    void a_run_with_matching_records_is_accepted() {
        UUID run = insertRun(DAY);
        UUID tx = UUID.randomUUID();
        insertRecord("clearing_records", run, tx, tx, "CAPTURE", 15_000);
        insertRecord("issuer_records", run, tx, tx, "CAPTURE", 15_000);

        String status = jdbc.queryForObject("SELECT status FROM recon_runs WHERE id = ?", String.class, run);
        assertThat(status).isEqualTo("RUNNING");
    }

    @Test
    void the_same_day_cannot_be_reconciled_twice() {
        insertRun(DAY);

        // clearing.file.ready published again for the same date
        assertThatThrownBy(() -> insertRun(DAY)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_operation_is_stored_once_per_run_but_a_refund_is_another_operation() {
        UUID run = insertRun(DAY);
        UUID tx = UUID.randomUUID();
        insertRecord("clearing_records", run, tx, tx, "CAPTURE", 15_000);
        insertRecord("clearing_records", run, tx, UUID.randomUUID(), "REFUND", 5_000);   // partial refund
        insertRecord("clearing_records", run, tx, UUID.randomUUID(), "REFUND", 2_000);   // a second one

        assertThatThrownBy(() -> insertRecord("clearing_records", run, tx, tx, "CAPTURE", 15_000))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // After a failed statement PostgreSQL rejects the rest of the transaction:
    // one expected failure per test (invocation).

    @ParameterizedTest
    @CsvSource({"CAPTURE, 0", "CAPTURE, -100", "DEBIT, 15000", "TOPUP, 15000"})
    void only_positive_amounts_and_clearing_file_types(String type, long amountCents) {
        UUID run = insertRun(DAY);
        UUID tx = UUID.randomUUID();

        assertThatThrownBy(() -> insertRecord("issuer_records", run, tx, tx, type, amountCents))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_discrepancy_of_each_kind_is_accepted() {
        UUID run = insertRun(DAY);

        insertDiscrepancy(run, "MISSING_AT_CLEARING", null, 15_000L);
        insertDiscrepancy(run, "MISSING_AT_ISSUER", 15_000L, null);
        insertDiscrepancy(run, "AMOUNT_MISMATCH", 15_000L, 14_000L);

        Integer open = jdbc.queryForObject(
                "SELECT count(*) FROM discrepancies WHERE run_id = ? AND status = 'OPEN'", Integer.class, run);
        assertThat(open).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "MISSING_AT_CLEARING, 15000, 15000",   // missing at clearing, but a clearing amount
            "MISSING_AT_ISSUER,   NULL,  15000",   // missing at issuer, but an issuer amount
            "AMOUNT_MISMATCH,     15000, 15000",   // same amounts: not a mismatch
            "AMOUNT_MISMATCH,     15000, NULL",
            "UNKNOWN,             15000, 14000"
    }, nullValues = "NULL")
    void a_discrepancy_with_amounts_that_do_not_fit_its_kind_is_refused(
            String kind, Long clearingCents, Long issuerCents) {
        UUID run = insertRun(DAY);

        assertThatThrownBy(() -> insertDiscrepancy(run, kind, clearingCents, issuerCents))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest   // V101
    @EnumSource(RefusalReason.class)
    void every_refusal_reason_fits_a_capture_of_the_file(RefusalReason reason) {
        insertDiscrepancy(insertRun(DAY), "MISSING_AT_ISSUER", 15_000L, null);

        assertThat(jdbc.update("UPDATE discrepancies SET refusal_reason = ?", reason.name())).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "refusal_reason = 'BECAUSE'",
            "refusal_reason = 'REVERSED', record_type = 'REFUND'",
            "refusal_reason = 'REVERSED', kind = 'MISSING_AT_CLEARING', clearing_amount_cents = NULL, issuer_amount_cents = 1"
    })
    void any_other_refusal_reason_is_refused(String change) {
        insertDiscrepancy(insertRun(DAY), "MISSING_AT_ISSUER", 15_000L, null);

        assertThatThrownBy(() -> jdbc.update("UPDATE discrepancies SET " + change))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("refus");
    }

    @Test
    void the_same_event_is_processed_once() {
        UUID eventId = UUID.randomUUID();
        jdbc.update("INSERT INTO processed_events (event_id) VALUES (?)", eventId);

        assertThatThrownBy(() -> jdbc.update("INSERT INTO processed_events (event_id) VALUES (?)", eventId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID insertRun(LocalDate day) {
        return jdbc.queryForObject("INSERT INTO recon_runs (run_date) VALUES (?) RETURNING id", UUID.class, day);
    }

    private void insertRecord(String table, UUID run, UUID tx, UUID operation, String type, long amountCents) {
        jdbc.update("INSERT INTO " + table
                        + " (run_id, transaction_id, operation_id, record_type, amount_cents) VALUES (?, ?, ?, ?, ?)",
                run, tx, operation, type, amountCents);
    }

    private void insertDiscrepancy(UUID run, String kind, Long clearingCents, Long issuerCents) {
        UUID tx = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO discrepancies (run_id, transaction_id, operation_id, record_type, kind,
                                           clearing_amount_cents, issuer_amount_cents)
                VALUES (?, ?, ?, 'CAPTURE', ?, ?, ?)
                """, run, tx, tx, kind, clearingCents, issuerCents);
    }
}
