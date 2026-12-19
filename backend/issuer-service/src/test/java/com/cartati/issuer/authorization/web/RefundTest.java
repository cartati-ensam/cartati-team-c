package com.cartati.issuer.authorization.web;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.service.IssuerOperationService;
import com.cartati.issuer.authorization.service.IssuerOperationService.IssuerOperation;
import com.cartati.issuer.authorization.service.IssuerOperationService.Kind;
import com.cartati.issuer.authorization.service.RefundService;
import com.cartati.issuer.authorization.service.ReversalService;
import com.cartati.issuer.authorization.support.TestBeans;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-110: POST /api/issuer/refunds, called like the switch would. Real JSON, real PostgreSQL.
 * By default: 1 000,00 MAD on the account, a payment of 200,00 approved and reserved (available 800,00).
 * The busy account (500 ms) is in ResponseTimeTest.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class RefundTest {

    private static final String REFUNDS = "/api/issuer/refunds";
    private static final OpenApiInteractionValidator CONTRACT = OpenApiInteractionValidator
            .createForSpecificationUrl(RefundTest.class.getResource("/contracts/switch-issuer.yaml").toString())
            .build();

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired RefundService service;
    @Autowired ReversalService reversals;
    @Autowired IssuerOperationService reconciliationView;
    @Autowired CardOperationPublisher publisher;
    @Autowired TransactionTemplate transaction;
    @Autowired ObjectMapper json;

    private UUID account;
    private UUID card;
    private UUID payment;

    @BeforeEach
    void anApprovedPayment() {
        account = account("CHECKING", 100_000L);
        card = UUID.randomUUID();
        payment = payment(20_000L);
    }

    // ── the refund ──────────────────────────────────────────────────────────

    @Test
    void a_refund_credits_the_account_and_follows_the_contract() throws Exception {
        UUID refund = UUID.randomUUID();

        refund(refund, payment, 5_000L)
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(CONTRACT))
                .andExpect(jsonPath("$.refundId").value(refund.toString()))
                .andExpect(jsonPath("$.transactionId").value(payment.toString()))
                .andExpect(jsonPath("$.status").value("REMBOURSEE"))
                .andExpect(jsonPath("$.amountMinor").value(5_000))
                .andExpect(jsonPath("$.refusalCode").doesNotExist())
                .andExpect(jsonPath("$.respondedAt").value("2027-02-14T10:00:00Z"));

        assertMoney(105_000L, 20_000L);      // available: 1 050 − 200 = 850,00
        assertThat(jdbc.queryForMap("""
                SELECT account_id, transaction_id, amount_cents FROM ledger_entries
                WHERE operation_id = ? AND entry_type = 'REFUND'
                """, refund))
                .containsEntry("account_id", account)
                .containsEntry("transaction_id", payment)
                .containsEntry("amount_cents", 5_000L);
    }

    @Test
    void the_card_history_gets_one_event_refund_remboursee() throws Exception {
        UUID refund = UUID.randomUUID();

        refund(refund, payment, 5_000L).andExpect(status().isOk());

        List<JsonNode> events = events(refund);
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        List<String> fields = new ArrayList<>();
        event.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("eventId", "eventType", "schemaVersion", "occurredAt",
                "operationId", "transactionId", "type", "cardId", "status", "amountMinor", "currency", "merchantId",
                "balanceAfterMinor");
        assertThat(event.get("type").asText()).isEqualTo("REFUND");
        assertThat(event.get("status").asText()).isEqualTo("REMBOURSEE");
        assertThat(event.get("transactionId").asText()).isEqualTo(payment.toString());
        assertThat(event.get("cardId").asText()).isEqualTo(card.toString());
        assertThat(event.get("merchantId").asText()).isEqualTo("M-001");
        assertThat(event.get("amountMinor").asLong()).as("this refund, not the payment").isEqualTo(5_000L);
        assertThat(event.get("currency").asText()).isEqualTo("MAD");
        assertThat(event.get("balanceAfterMinor").asLong()).as("available").isEqualTo(85_000L);
    }

    @Test
    void the_event_cannot_be_written_outside_the_transaction_of_the_refund() {
        assertThatThrownBy(() -> publisher.paymentRefunded(null, null, null))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void the_reconciliation_sees_the_payment_and_its_refund() throws Exception {
        UUID refund = UUID.randomUUID();
        refund(refund, payment, 5_000L).andExpect(status().isOk());

        assertThat(reconciliationView.findByDayOrOperationIds(LocalDate.of(1999, 1, 1), List.of(payment, refund)))
                .containsExactlyInAnyOrder(
                        new IssuerOperation(payment, payment, Kind.PAYMENT, 20_000L),
                        new IssuerOperation(payment, refund, Kind.REFUND, 5_000L));
    }

    @Test
    void a_refund_gives_back_neither_the_daily_limit_nor_changes_the_payment() throws Exception {
        refund(UUID.randomUUID(), payment, 20_000L).andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT sum(amount_cents) FROM daily_spend WHERE card_id = ?", Long.class, card))
                .isEqualTo(20_000L);
        assertThat(jdbc.queryForObject("SELECT status FROM authorizations WHERE transaction_id = ?", String.class,
                payment)).isEqualTo("AUTORISEE");
    }

    @Test
    void a_prepaid_card_is_refunded_even_above_its_maximum_balance() throws Exception {
        account = account("PREPAID", 50_000L);
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 50000, 200000, 50000, 0)
                """, card, account);

        refund(UUID.randomUUID(), payment(20_000L), 10_000L).andExpect(status().isOk());

        assertMoney(60_000L, 20_000L);
    }

    // ── several refunds of one payment ──────────────────────────────────────

    @Test
    void a_payment_is_refunded_in_several_parts_up_to_its_amount_and_no_more() throws Exception {
        refund(UUID.randomUUID(), payment, 5_000L).andExpect(status().isOk());
        refund(UUID.randomUUID(), payment, 10_000L).andExpect(status().isOk());

        refused(refund(UUID.randomUUID(), payment, 5_001L), 409, "REFUND_EXCEEDS_PAYMENT")
                .andExpect(jsonPath("$.transactionId").value(payment.toString()));
        assertMoney(115_000L, 20_000L);

        refund(UUID.randomUUID(), payment, 5_000L).andExpect(status().isOk());   // exactly the rest
        refused(refund(UUID.randomUUID(), payment, 1L), 409, "REFUND_EXCEEDS_PAYMENT");
        assertMoney(120_000L, 20_000L);                                          // available: 1 000,00 again
    }

    @Test
    void the_refunds_of_another_payment_do_not_count() throws Exception {
        UUID other = payment(20_000L);
        refund(UUID.randomUUID(), other, 20_000L).andExpect(status().isOk());

        refund(UUID.randomUUID(), payment, 20_000L).andExpect(status().isOk());

        assertMoney(140_000L, 40_000L);
    }

    @Test
    void the_largest_amount_is_refused_without_error() throws Exception {
        refused(refund(UUID.randomUUID(), payment, Long.MAX_VALUE), 409, "REFUND_EXCEEDS_PAYMENT");
    }

    // ── retries ─────────────────────────────────────────────────────────────

    @Test
    void the_same_refund_three_times_credits_once_and_answers_the_same() throws Exception {
        UUID refund = UUID.randomUUID();

        for (int i = 0; i < 3; i++) {      // a full refund: a second credit would exceed the payment
            refund(refund, payment, 20_000L)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("REMBOURSEE"));
        }

        assertMoney(120_000L, 20_000L);
        assertThat(refundLines(payment)).isEqualTo(1);
        assertThat(events(refund)).hasSize(1);
    }

    @Test
    void the_same_refund_id_with_other_data_is_a_conflict_and_credits_nothing_more() throws Exception {
        UUID refund = UUID.randomUUID();
        UUID other = payment(20_000L);
        refund(refund, payment, 5_000L).andExpect(status().isOk());

        refused(refund(refund, payment, 6_000L), 409, "IDEMPOTENCY_CONFLICT");
        refused(refund(refund, other, 5_000L), 409, "IDEMPOTENCY_CONFLICT");
        refused(refund(refund, UUID.randomUUID(), 5_000L), 409, "IDEMPOTENCY_CONFLICT");
        refused(send(body(refund, payment, 5_000L).replace("MAD", "EUR")), 409, "IDEMPOTENCY_CONFLICT");

        assertMoney(105_000L, 40_000L);
    }

    // ── at the same time ────────────────────────────────────────────────────

    @Test
    void the_same_refund_sent_many_times_at_once_credits_once() throws Exception {
        UUID refund = UUID.randomUUID();

        for (CompletableFuture<RefundResponse> one : atOnce(8, i -> refund, 20_000L)) {
            assertThat(one.get(20, TimeUnit.SECONDS).status()).isEqualTo(RefundResponse.Status.REMBOURSEE);
        }

        assertMoney(120_000L, 20_000L);
        assertThat(refundLines(payment)).isEqualTo(1);
        assertThat(events(refund)).hasSize(1);
    }

    @Test
    void different_refunds_at_once_never_give_back_more_than_the_payment() throws Exception {
        int refused = 0;
        for (CompletableFuture<RefundResponse> one : atOnce(5, i -> UUID.randomUUID(), 8_000L)) {
            try {
                one.get(20, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                assertThat(e.getCause()).hasMessageContaining("EXCEEDS_PAYMENT");
                refused++;
            }
        }

        assertThat(refused).as("2 × 80,00 fit in 200,00").isEqualTo(3);
        assertMoney(116_000L, 20_000L);
    }

    @Test
    void a_payment_reserved_while_the_refund_waits_is_not_lost() throws Exception {
        CompletableFuture<RefundResponse> waiting = transaction.execute(tx -> {
            jdbc.queryForObject("SELECT id FROM accounts WHERE id = ? FOR UPDATE", UUID.class, account);
            CompletableFuture<RefundResponse> call = atOnce(1, i -> UUID.randomUUID(), 5_000L).get(0);
            awaitBlockedQuery();
            jdbc.update("UPDATE accounts SET hold_cents = hold_cents + 10000, version = version + 1 WHERE id = ?",
                    account);
            return call;
        });

        waiting.get(20, TimeUnit.SECONDS);
        assertMoney(105_000L, 30_000L);
    }

    @Test
    void a_reversal_committed_while_the_refund_waits_wins() {
        CompletableFuture<RefundResponse> waiting = transaction.execute(tx -> {
            jdbc.update("UPDATE authorizations SET status = 'ANNULEE', version = version + 1 WHERE transaction_id = ?",
                    payment);
            CompletableFuture<RefundResponse> call = atOnce(1, i -> UUID.randomUUID(), 5_000L).get(0);
            awaitBlockedQuery();
            return call;
        });

        assertThatThrownBy(() -> waiting.get(20, TimeUnit.SECONDS))
                .cause().hasMessageContaining("PAYMENT_NOT_APPROVED");
        assertThat(refundLines(payment)).isZero();
    }

    @Test
    void the_same_refund_id_for_two_payments_at_the_same_time_credits_one_only() throws Exception {
        UUID refund = UUID.randomUUID();
        UUID other = payment(20_000L);
        UUID otherAccount = account("CHECKING", 0L);

        // an uncommitted line with this refundId: the refund waits on UNIQUE, after its own look-up
        CompletableFuture<RefundResponse> waiting = transaction.execute(tx -> {
            jdbc.update("""
                    INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents)
                    VALUES (?, ?, ?, 'REFUND', 5000)
                    """, otherAccount, other, refund);
            CompletableFuture<RefundResponse> call = atOnce(1, i -> refund, 5_000L).get(0);
            awaitBlockedQuery();
            return call;
        });

        assertThatThrownBy(() -> waiting.get(20, TimeUnit.SECONDS))
                .cause().hasMessageContaining("refundId already used");
        assertMoney(100_000L, 40_000L);
        assertThat(events(refund)).isEmpty();
    }

    // ── refund, then reversal ───────────────────────────────────────────────

    @Test
    void a_reversal_after_a_refund_gives_nothing_more() throws Exception {
        refund(UUID.randomUUID(), payment, 5_000L).andExpect(status().isOk());

        assertThat(reversals.reverse(payment).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertMoney(105_000L, 20_000L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?", Integer.class,
                payment)).as("the DEBIT only, no REVERSAL").isEqualTo(1);
        assertThat(events(payment)).as("no REVERSAL event").isEmpty();
    }

    @Test
    void a_reversed_payment_cannot_be_refunded() throws Exception {
        reversals.reverse(payment);

        refused(refund(UUID.randomUUID(), payment, 5_000L), 409, "INVALID_STATUS_TRANSITION");

        assertMoney(100_000L, 0L);
    }

    // ── refused requests ────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"REFUSEE", "OTP_REQUIRED", "ANNULEE"})
    void a_payment_that_is_not_approved_cannot_be_refunded(String status) throws Exception {
        jdbc.update("UPDATE authorizations SET status = ?, refusal_code = ? WHERE transaction_id = ?",
                status, "REFUSEE".equals(status) ? "PLAFOND_DEPASSE" : null, payment);

        refused(refund(UUID.randomUUID(), payment, 100L), 409, "INVALID_STATUS_TRANSITION");

        assertMoney(100_000L, 20_000L);
    }

    @Test
    void a_reversal_received_before_its_payment_cannot_be_refunded() throws Exception {
        UUID neverAuthorized = UUID.randomUUID();
        reversals.reverse(neverAuthorized);

        refused(refund(UUID.randomUUID(), neverAuthorized, 100L), 409, "INVALID_STATUS_TRANSITION");
    }

    @Test
    void an_unknown_payment_is_404() throws Exception {
        refused(refund(UUID.randomUUID(), UUID.randomUUID(), 100L), 404, "NOT_FOUND");
    }

    @Test
    void a_closed_account_is_not_credited() throws Exception {
        jdbc.update("UPDATE accounts SET status = 'CLOSED' WHERE id = ?", account);

        refused(refund(UUID.randomUUID(), payment, 100L), 409, "ACCOUNT_CLOSED");

        assertMoney(100_000L, 20_000L);
    }

    @Test
    void another_currency_than_the_payment_is_400() throws Exception {
        refused(send(body(UUID.randomUUID(), payment, 100L).replace("MAD", "EUR")), 400, "VALIDATION_ERROR");

        assertMoney(100_000L, 20_000L);
    }

    @Test
    void an_invalid_body_is_400_and_names_the_field() throws Exception {
        refused(refund(UUID.randomUUID(), payment, 0L), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        refused(refund(UUID.randomUUID(), payment, -100L), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        refused(send("{}"), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.refundId").exists())
                .andExpect(jsonPath("$.errors.transactionId").exists())
                .andExpect(jsonPath("$.errors.amountMinor").exists())
                .andExpect(jsonPath("$.errors.currency").exists())
                .andExpect(jsonPath("$.errors.requestedAt").exists());
        refused(send(body(UUID.randomUUID(), payment, 100L).replace("Retour client", "x".repeat(256))),
                400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.reason").exists());

        assertMoney(100_000L, 20_000L);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions refund(UUID refundId, UUID transactionId, long amountMinor) throws Exception {
        return send(body(refundId, transactionId, amountMinor));
    }

    private ResultActions send(String body) throws Exception {
        return mvc.perform(post(REFUNDS).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static ResultActions refused(ResultActions result, int httpStatus, String code) throws Exception {
        return result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(code));
    }

    private static String body(UUID refundId, UUID transactionId, long amountMinor) {
        return """
                { "refundId": "%s", "transactionId": "%s", "amountMinor": %d, "currency": "MAD",
                  "reason": "Retour client", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(refundId, transactionId, amountMinor);
    }

    /** Refunds of the default payment, started together. */
    private List<CompletableFuture<RefundResponse>> atOnce(int count, IntFunction<UUID> refundId, long amountMinor) {
        UUID transactionId = payment;
        return IntStream.range(0, count)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> service.refund(new RefundRequest(
                        refundId.apply(i), transactionId, amountMinor, "MAD", null, Instant.now()))))
                .toList();
    }

    /** Until a query waits for a lock in this database. Asked from a thread outside the current transaction. */
    private void awaitBlockedQuery() {
        Instant limit = Instant.now().plusSeconds(8);
        while (CompletableFuture.supplyAsync(() -> jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock'
                """, Integer.class)).join() == 0) {
            assertThat(Instant.now()).as("no query ever waited for a lock").isBefore(limit);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private UUID account(String type, long balanceCents) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES (?, ?, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class, type, balanceCents);
    }

    /** An approved payment on the current account and card, as AuthorizationService leaves it. */
    private UUID payment(long amountCents) {
        UUID transactionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, card_id, amount_cents, currency, merchant_id,
                                            pan_masked, status, authorization_code)
                VALUES (?, ?, ?, ?, 'MAD', 'M-001', '497010******1234', 'AUTORISEE', 'A1B2C3')
                """, transactionId, account, card, amountCents);
        jdbc.update("""
                INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents, created_at)
                VALUES (?, ?, ?, 'DEBIT', ?, ?)
                """, account, transactionId, transactionId, amountCents,
                TestBeans.TODAY.atTime(9, 0).atOffset(ZoneOffset.UTC));
        jdbc.update("UPDATE accounts SET hold_cents = hold_cents + ? WHERE id = ?", amountCents, account);
        jdbc.update("""
                INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (?, ?, ?)
                ON CONFLICT (card_id, spend_date) DO UPDATE SET amount_cents = daily_spend.amount_cents + EXCLUDED.amount_cents
                """, card, TestBeans.TODAY, amountCents);
        return transactionId;
    }

    private void assertMoney(long balanceCents, long holdCents) {
        assertThat(jdbc.queryForMap("SELECT balance_cents, hold_cents FROM accounts WHERE id = ?", account))
                .containsEntry("balance_cents", balanceCents)
                .containsEntry("hold_cents", holdCents);
    }

    private int refundLines(UUID transactionId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE transaction_id = ? AND entry_type = 'REFUND'",
                Integer.class, transactionId);
    }

    private List<JsonNode> events(UUID operationId) {
        return jdbc.queryForList("SELECT payload::text FROM outbox_events WHERE payload->>'operationId' = ?",
                String.class, operationId.toString()).stream().map(this::read).toList();
    }

    private JsonNode read(String payload) {
        try {
            return json.readTree(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
