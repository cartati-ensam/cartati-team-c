package com.cartati.issuer.reconciliation.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The report API of CFL-118: real JSON, real PostgreSQL, the rows the batch would have written. */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class ReconciliationReportControllerTest {

    private static final LocalDate DAY = LocalDate.of(2027, 1, 15);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    private final UUID payment = UUID.randomUUID();

    @BeforeEach
    void noRun() {
        jdbc.update("DELETE FROM discrepancies");
        jdbc.update("DELETE FROM recon_runs");
    }

    @Test
    void the_report_lists_the_discrepancies_of_the_day() throws Exception {
        UUID refund = UUID.randomUUID();
        UUID run = run(DAY, "COMPLETED", 42, 3);
        discrepancy(run, payment, payment, "CAPTURE", "AMOUNT_MISMATCH", 15_000L, 14_000L);
        discrepancy(run, payment, refund, "REFUND", "MISSING_AT_ISSUER", 4_000L, null);
        discrepancy(run, refund, refund, "CAPTURE", "MISSING_AT_CLEARING", null, 900L);
        jdbc.update("UPDATE discrepancies SET refusal_reason = 'ABOVE_AUTHORIZED_AMOUNT' WHERE operation_id = ?",
                payment);

        report("2027-01-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value("2027-01-15"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.matchedCount").value(42))
                .andExpect(jsonPath("$.mismatchCount").value(3))
                .andExpect(jsonPath("$.discrepancies.length()").value(3))
                .andExpect(jsonPath("$.discrepancies[0].transactionId").value(payment.toString()))
                .andExpect(jsonPath("$.discrepancies[0].type").value("CAPTURE"))
                .andExpect(jsonPath("$.discrepancies[0].kind").value("AMOUNT_MISMATCH"))
                .andExpect(jsonPath("$.discrepancies[0].clearingAmountMinor").value(15_000))
                .andExpect(jsonPath("$.discrepancies[0].issuerAmountMinor").value(14_000))
                .andExpect(jsonPath("$.discrepancies[0].refusalReason").value("ABOVE_AUTHORIZED_AMOUNT"))
                .andExpect(jsonPath("$.discrepancies[0].status").value("OPEN"))
                // the side where the operation is missing has no amount at all: not 0, not null
                .andExpect(jsonPath("$.discrepancies[1].kind").value("MISSING_AT_CLEARING"))
                .andExpect(jsonPath("$.discrepancies[1].clearingAmountMinor").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.discrepancies[1].issuerAmountMinor").value(900))
                .andExpect(jsonPath("$.discrepancies[1].refusalReason").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.discrepancies[2].operationId").value(refund.toString()))
                .andExpect(jsonPath("$.discrepancies[2].transactionId").value(payment.toString()))
                .andExpect(jsonPath("$.discrepancies[2].issuerAmountMinor").doesNotHaveJsonPath());
    }

    @Test
    void the_date_filters_the_discrepancies() throws Exception {
        UUID otherRun = run(DAY.minusDays(1), "COMPLETED", 0, 1);
        discrepancy(otherRun, payment, payment, "CAPTURE", "MISSING_AT_ISSUER", 4_000L, null);
        run(DAY, "COMPLETED", 5, 0);

        report("2027-01-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.matchedCount").value(5))
                .andExpect(jsonPath("$.discrepancies").isEmpty());
        report("2027-01-14").andExpect(status().isOk())
                .andExpect(jsonPath("$.discrepancies.length()").value(1));
    }

    @Test
    void a_failed_day_is_shown_as_failed_not_as_a_day_without_discrepancy() throws Exception {
        run(DAY, "FAILED", 0, 0);

        report("2027-01-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
    }

    @Test
    void a_day_never_reconciled_is_404() throws Exception {
        report("2027-01-15").andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://cartati/errors/not-found"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hier", "15-01-2027", "2027-02-30"})
    void an_invalid_date_is_400(String date) throws Exception {
        report(date).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    private ResultActions report(String date) throws Exception {
        return mvc.perform(get("/api/reconciliation/reports/" + date));
    }

    private UUID run(LocalDate day, String status, int matched, int mismatched) {
        return jdbc.queryForObject("""
                INSERT INTO recon_runs (run_date, status, matched_count, mismatch_count)
                VALUES (?, ?, ?, ?) RETURNING id
                """, UUID.class, day, status, matched, mismatched);
    }

    private void discrepancy(UUID run, UUID transactionId, UUID operationId, String type, String kind,
                             Long clearing, Long issuer) {
        jdbc.update("""
                INSERT INTO discrepancies (run_id, transaction_id, operation_id, record_type, kind,
                                           clearing_amount_cents, issuer_amount_cents)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, run, transactionId, operationId, type, kind, clearing, issuer);
    }
}
