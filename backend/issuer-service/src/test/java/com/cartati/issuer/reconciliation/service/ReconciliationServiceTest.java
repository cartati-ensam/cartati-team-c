package com.cartati.issuer.reconciliation.service;

import static com.cartati.issuer.reconciliation.support.ClearingFiles.Line.capture;
import static com.cartati.issuer.reconciliation.support.ClearingFiles.Line.refund;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.reconciliation.client.ClearingFileClient;
import com.cartati.issuer.reconciliation.exception.ClearingFileUnavailableException;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;
import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;
import com.cartati.issuer.reconciliation.service.ReconciliationService.Outcome;
import com.cartati.issuer.reconciliation.support.ClearingFiles;

/**
 * The batch, its debits and its report on a real PostgreSQL, with a fake download (CFL-116, CFL-117, CFL-159).
 * Nothing is rolled back (the transactions of the batch are part of the test), so each test works on its own day.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
class ReconciliationServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final AtomicInteger DAYS = new AtomicInteger();

    @MockBean ClearingFileClient client;
    @Autowired ReconciliationService reconciliation;
    @Autowired JdbcTemplate jdbc;

    /** Two days apart: the "day before" of a test is never the day of another one. */
    private final LocalDate day = LocalDate.of(2027, 1, 2).plusDays(2L * DAYS.getAndIncrement());
    private final Instant noon = day.atTime(12, 0).toInstant(ZoneOffset.UTC);
    private final UUID payment = UUID.randomUUID();
    private UUID account;

    @BeforeEach
    void anAccount() {
        account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
    }

    @Test
    void the_same_operations_on_both_sides_match() {
        UUID refundId = UUID.randomUUID();
        approved(payment, 15_000);
        ledger(payment, refundId, "REFUND", 4_000, noon);
        ClearingFiles file = published(capture(payment, 15_000), refund(payment, refundId, 4_000));

        assertThat(reconciliation.reconcile(file.event())).isEqualTo(Outcome.COMPLETED);

        assertRun("COMPLETED", 2, 0);
        assertThat(lines("clearing_records")).isEqualTo(2);
        assertThat(lines("issuer_records")).isEqualTo(2);
        assertThat(report()).isEmpty();
    }

    @Test
    void each_kind_of_difference_is_in_the_report_once() {
        UUID onlyIssuer = UUID.randomUUID();
        UUID otherAmount = UUID.randomUUID();
        UUID onlyClearing = UUID.randomUUID();
        approved(payment, 15_000);
        ledger(onlyIssuer, onlyIssuer, "DEBIT", 1_000, noon);
        ledger(otherAmount, otherAmount, "DEBIT", 2_000, noon);
        ClearingFiles file = published(capture(payment, 15_000), capture(otherAmount, 2_500),
                capture(onlyClearing, 3_000));

        reconciliation.reconcile(file.event());

        assertRun("COMPLETED", 1, 3);
        assertThat(report()).containsExactlyInAnyOrder(   // and nothing about the payment that matches
                new Discrepancy(onlyIssuer, onlyIssuer, "CAPTURE", "MISSING_AT_CLEARING", null, 1_000L, "OPEN"),
                new Discrepancy(onlyClearing, onlyClearing, "CAPTURE", "MISSING_AT_ISSUER", 3_000L, null, "OPEN"),
                new Discrepancy(otherAmount, otherAmount, "CAPTURE", "AMOUNT_MISMATCH", 2_500L, 2_000L, "OPEN"));
    }

    @Test
    void a_refund_in_discrepancy_keeps_its_own_id_and_the_one_of_the_payment() {
        UUID lostRefund = UUID.randomUUID();
        UUID wrongRefund = UUID.randomUUID();
        approved(payment, 15_000);
        ledger(payment, wrongRefund, "REFUND", 4_000, noon);
        ClearingFiles file = published(capture(payment, 15_000),
                refund(payment, lostRefund, 1_000), refund(payment, wrongRefund, 4_500));

        reconciliation.reconcile(file.event());

        assertRun("COMPLETED", 1, 2);
        assertThat(report()).containsExactlyInAnyOrder(
                new Discrepancy(payment, lostRefund, "REFUND", "MISSING_AT_ISSUER", 1_000L, null, "OPEN"),
                new Discrepancy(payment, wrongRefund, "REFUND", "AMOUNT_MISMATCH", 4_500L, 4_000L, "OPEN"));
    }

    @Test
    void the_same_file_announced_again_does_not_duplicate_the_report() {
        ClearingFiles file = published(capture(payment, 15_000));   // unknown to the issuer

        reconciliation.reconcile(file.event());
        reconciliation.reconcile(file.event());

        assertRun("COMPLETED", 0, 1);
        assertThat(report()).hasSize(1);
    }

    @Test
    void a_payment_authorized_before_midnight_and_captured_the_next_day_matches() {
        approved(payment, 15_000, day.atStartOfDay().toInstant(ZoneOffset.UTC).minusSeconds(60));

        reconciliation.reconcile(published(capture(payment, 15_000)).event());

        assertRun("COMPLETED", 1, 0);
    }

    @Test
    void a_day_without_any_operation_is_completed() {
        assertThat(reconciliation.reconcile(published().event())).isEqualTo(Outcome.COMPLETED);

        assertRun("COMPLETED", 0, 0);
    }

    @Test
    void the_same_file_announced_again_changes_nothing() {
        approved(payment, 15_000);
        ClearingFiles file = published(capture(payment, 15_000));
        ClearingFileReadyEvent first = file.event();
        ClearingFileReadyEvent second = file.event();   // same file, new eventId

        assertThat(reconciliation.reconcile(first)).isEqualTo(Outcome.COMPLETED);
        assertThat(reconciliation.reconcile(first)).isEqualTo(Outcome.ALREADY_RECONCILED);
        assertThat(reconciliation.reconcile(second)).isEqualTo(Outcome.ALREADY_RECONCILED);

        assertRun("COMPLETED", 1, 0);
        assertThat(lines("clearing_records")).isEqualTo(1);
        assertThat(processed(first)).isTrue();
        assertThat(processed(second)).isTrue();
        verify(client).download(file.path());   // once in all
    }

    @Test
    void two_deliveries_at_the_same_time_reconcile_once() throws Exception {
        approved(payment, 15_000);
        ClearingFiles file = ClearingFiles.of(day, capture(payment, 15_000));
        CyclicBarrier bothDownloaded = new CyclicBarrier(2);
        when(client.download(file.path())).thenAnswer(call -> {
            bothDownloaded.await(10, TimeUnit.SECONDS);   // both are past the first check
            return file.content();
        });

        var one = CompletableFuture.supplyAsync(() -> reconciliation.reconcile(file.event()));
        var two = CompletableFuture.supplyAsync(() -> reconciliation.reconcile(file.event()));

        assertThat(List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(Outcome.COMPLETED, Outcome.ALREADY_RECONCILED);
        assertRun("COMPLETED", 1, 0);
        assertThat(lines("clearing_records")).isEqualTo(1);
    }

    @Test
    void a_failed_day_can_be_run_again_with_the_same_event() {
        approved(payment, 15_000);
        ClearingFiles file = ClearingFiles.of(day, capture(payment, 15_000));
        ClearingFileReadyEvent event = file.event();
        when(client.download(file.path()))
                .thenThrow(new ClearingFileUnavailableException("HTTP 503"))
                .thenReturn(file.content());

        assertThatThrownBy(() -> reconciliation.reconcile(event)).isInstanceOf(ClearingFileUnavailableException.class);
        assertRun("FAILED", 0, 0);
        assertThat(processed(event)).isFalse();   // not consumed: the retry must not be taken for a duplicate

        assertThat(reconciliation.reconcile(event)).isEqualTo(Outcome.COMPLETED);
        assertRun("COMPLETED", 1, 0);
    }

    @Test
    void a_failure_in_the_middle_of_the_batch_leaves_no_line() {
        // the ledger breaks a rule of issuer_records (transaction_id NOT NULL) after the clearing lines are stored
        ledger(null, payment, "DEBIT", 15_000, noon);
        ClearingFiles file = published(capture(payment, 15_000));

        assertThatThrownBy(() -> reconciliation.reconcile(file.event())).isInstanceOf(RuntimeException.class);

        assertRun("FAILED", 0, 0);
        assertThat(lines("clearing_records")).isZero();
        assertThat(lines("issuer_records")).isZero();
    }

    @Test
    void a_changed_file_is_not_reconciled() {
        ClearingFiles announced = ClearingFiles.of(day, capture(payment, 15_000));
        when(client.download(announced.path())).thenReturn(ClearingFiles.of(day, capture(payment, 99_000)).content());

        assertThatThrownBy(() -> reconciliation.reconcile(announced.event()))
                .isInstanceOf(InvalidClearingFileException.class).hasMessageContaining("sha256");

        assertRun("FAILED", 0, 0);
    }

    @Test
    void an_event_whose_path_is_another_day_is_refused_without_any_download() {
        ClearingFileReadyEvent good = ClearingFiles.of(day).event();
        String otherPath = "/api/clearing/files/" + day.plusDays(1);
        ClearingFileReadyEvent bad = new ClearingFileReadyEvent(good.eventId(), good.eventType(), good.schemaVersion(),
                good.occurredAt(), good.fileId(), day, otherPath, 0, 0L, "MAD", good.sha256());

        assertThatThrownBy(() -> reconciliation.reconcile(bad)).isInstanceOf(InvalidClearingFileException.class);

        verify(client, never()).download(otherPath);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recon_runs WHERE run_date = ?", Integer.class, day)).isZero();
    }

    // ── the captured payments are debited (CFL-159) ─────────────────────────

    @Test
    void a_captured_payment_is_debited_and_a_refund_line_moves_nothing() {
        approved(payment, 15_000);
        UUID notCaptured = UUID.randomUUID();
        approved(notCaptured, 1_000);
        UUID refundId = UUID.randomUUID();
        ledger(notCaptured, refundId, "REFUND", 400, noon);

        reconciliation.reconcile(published(capture(payment, 15_000), refund(notCaptured, refundId, 400)).event());

        assertMoney(85_000, 1_000);   // the payment without CAPTURE line is still reserved
    }

    @Test
    void a_partial_capture_is_debited_before_the_comparison_so_it_is_not_a_difference() {
        approved(payment, 15_000);

        reconciliation.reconcile(published(capture(payment, 12_000)).event());

        assertMoney(88_000, 0);
        assertRun("COMPLETED", 1, 0);
    }

    @Test
    void a_refused_capture_is_in_the_report_and_does_not_stop_the_file() {
        UUID tooMuch = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        approved(tooMuch, 2_000);
        approved(payment, 15_000);

        reconciliation.reconcile(
                published(capture(tooMuch, 2_500), capture(unknown, 3_000), capture(payment, 15_000)).event());

        assertMoney(85_000, 2_000);
        assertRun("COMPLETED", 1, 2);
        assertThat(report()).containsExactlyInAnyOrder(
                new Discrepancy(tooMuch, tooMuch, "CAPTURE", "AMOUNT_MISMATCH", 2_500L, 2_000L, "OPEN"),
                new Discrepancy(unknown, unknown, "CAPTURE", "MISSING_AT_ISSUER", 3_000L, null, "OPEN"));
    }

    @Test
    void the_report_says_why_a_capture_was_refused() {   // CFL-160
        UUID tooMuch = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        UUID reversed = UUID.randomUUID();
        UUID released = UUID.randomUUID();
        UUID lostRefund = UUID.randomUUID();
        approved(payment, 15_000);
        approved(tooMuch, 2_000);
        cancelled(reversed, "REVERSAL");
        cancelled(released, "RELEASE");

        reconciliation.reconcile(published(capture(payment, 15_000), refund(payment, lostRefund, 100),
                capture(tooMuch, 2_500), capture(unknown, 3_000), capture(reversed, 1_000), capture(released, 1_000))
                .event());

        assertThat(refusalReasons()).containsExactlyInAnyOrderEntriesOf(Map.of(
                lostRefund, "none",   // a refund is only compared
                tooMuch, "ABOVE_AUTHORIZED_AMOUNT",
                unknown, "UNKNOWN_PAYMENT",
                reversed, "REVERSED",
                released, "RELEASED"));
        assertRun("COMPLETED", 1, 5);
    }

    @Test
    void a_refused_capture_with_the_same_amount_on_both_sides_is_never_reported_as_matched() {
        approved(payment, 15_000);
        jdbc.update("UPDATE authorizations SET currency = 'EUR' WHERE transaction_id = ?", payment);
        ClearingFiles file = published(capture(payment, 15_000));   // in MAD

        assertThatThrownBy(() -> reconciliation.reconcile(file.event())).isInstanceOf(IllegalStateException.class);

        assertRun("FAILED", 0, 0);
        assertMoney(100_000, 15_000);
    }

    @Test
    void a_capture_that_fails_does_not_stop_the_others_and_the_day_is_run_again_without_a_second_debit() {
        UUID broken = UUID.randomUUID();
        approved(broken, 2_000);
        approved(payment, 15_000);
        jdbc.update("DELETE FROM ledger_entries WHERE operation_id = ?", broken);   // approved without DEBIT: an error
        ClearingFiles file = published(capture(broken, 2_000), capture(payment, 15_000));
        ClearingFileReadyEvent event = file.event();

        assertThatThrownBy(() -> reconciliation.reconcile(event)).isInstanceOf(IllegalStateException.class);
        assertMoney(85_000, 2_000);
        assertRun("FAILED", 0, 0);
        assertThat(processed(event)).isFalse();

        ledger(broken, broken, "DEBIT", 2_000, noon);   // repaired
        assertThat(reconciliation.reconcile(event)).isEqualTo(Outcome.COMPLETED);
        assertMoney(83_000, 0);
        assertRun("COMPLETED", 2, 0);
    }

    @Test
    void the_debits_stay_when_the_comparison_fails() {
        approved(payment, 15_000);
        UUID wrong = UUID.randomUUID();
        ledger(null, wrong, "DEBIT", 1_000, noon);   // refused by issuer_records (transaction_id NOT NULL)
        ClearingFiles file = published(capture(payment, 15_000));

        assertThatThrownBy(() -> reconciliation.reconcile(file.event())).isInstanceOf(RuntimeException.class);

        assertRun("FAILED", 0, 0);
        assertMoney(85_000, 0);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** The file of the day, ready to be downloaded. */
    private ClearingFiles published(ClearingFiles.Line... lines) {
        ClearingFiles file = ClearingFiles.of(day, lines);
        when(client.download(file.path())).thenReturn(file.content());
        return file;
    }

    private void ledger(UUID transactionId, UUID operationId, String type, long amountCents, Instant at) {
        jdbc.update("""
                INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, account, transactionId, operationId, type, amountCents, at.atOffset(ZoneOffset.UTC));
    }

    /** A payment approved by the authorization module: its money is reserved, not debited yet. */
    private void approved(UUID transactionId, long amountCents) {
        approved(transactionId, amountCents, noon);
    }

    private void approved(UUID transactionId, long amountCents, Instant at) {
        jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, card_id, amount_cents, currency, merchant_id,
                                            pan_masked, status, authorization_code)
                VALUES (?, ?, gen_random_uuid(), ?, 'MAD', 'M-001', '497010******1234', 'AUTORISEE', 'A00001')
                """, transactionId, account, amountCents);
        jdbc.update("UPDATE accounts SET hold_cents = hold_cents + ? WHERE id = ?", amountCents, account);
        ledger(transactionId, transactionId, "DEBIT", amountCents, at);
    }

    /** An approved payment of 10,00 cancelled afterwards: by the merchant (REVERSAL) or expired (RELEASE). */
    private void cancelled(UUID transactionId, String entryType) {
        approved(transactionId, 1_000);
        jdbc.update("UPDATE authorizations SET status = 'ANNULEE' WHERE transaction_id = ?", transactionId);
        jdbc.update("UPDATE accounts SET hold_cents = hold_cents - 1000 WHERE id = ?", account);
        ledger(transactionId, transactionId, entryType, 1_000, noon);
    }

    /** operationId -> refusal reason, for each line of the report. */
    private Map<UUID, String> refusalReasons() {
        return jdbc.query("""
                SELECT d.operation_id, coalesce(d.refusal_reason, 'none') AS reason
                FROM discrepancies d JOIN recon_runs r ON r.id = d.run_id WHERE r.run_date = ?
                """, (row, n) -> Map.entry(row.getObject("operation_id", UUID.class), row.getString("reason")), day)
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** The account starts with 1 000,00 MAD. */
    private void assertMoney(long balanceCents, long holdCents) {
        assertThat(jdbc.queryForMap("SELECT balance_cents, hold_cents FROM accounts WHERE id = ?", account))
                .containsEntry("balance_cents", balanceCents)
                .containsEntry("hold_cents", holdCents);
    }

    /** One row of the report, without its technical columns. */
    private record Discrepancy(UUID transactionId, UUID operationId, String type, String kind,
                               Long clearingCents, Long issuerCents, String status) {
    }

    /** The report of the day, as stored. */
    private List<Discrepancy> report() {
        return jdbc.query("""
                SELECT d.* FROM discrepancies d JOIN recon_runs r ON r.id = d.run_id WHERE r.run_date = ?
                """, (row, n) -> new Discrepancy(
                        row.getObject("transaction_id", UUID.class), row.getObject("operation_id", UUID.class),
                        row.getString("record_type"), row.getString("kind"),
                        row.getObject("clearing_amount_cents", Long.class),
                        row.getObject("issuer_amount_cents", Long.class), row.getString("status")), day);
    }

    private void assertRun(String status, int matched, int mismatched) {
        assertThat(jdbc.queryForMap("SELECT status, matched_count, mismatch_count FROM recon_runs WHERE run_date = ?", day))
                .containsEntry("status", status)
                .containsEntry("matched_count", matched)
                .containsEntry("mismatch_count", mismatched);
    }

    private int lines(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table
                + " WHERE run_id = (SELECT id FROM recon_runs WHERE run_date = ?)", Integer.class, day);
    }

    private boolean processed(ClearingFileReadyEvent event) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, event.eventId()) == 1;
    }
}
