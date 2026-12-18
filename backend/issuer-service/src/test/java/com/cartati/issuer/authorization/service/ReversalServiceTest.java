package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-88: a reversal gives the reserved money back exactly once, whenever it arrives: after the
 * authorization, twice, during it, or before it. Real PostgreSQL, "today" is 2027-02-14 10:00 UTC.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class ReversalServiceTest {

    private static final LocalDate TODAY = TestBeans.TODAY;
    private static final String MASKED_PAN = "497010******1234";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired ReversalService reversals;
    @Autowired AuthorizationService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;
    @Autowired ObjectMapper json;

    private UUID accountId;
    private UUID cardId;

    /** 1 000,00 MAD on the account, daily limit 500,00 MAD. */
    @BeforeEach
    void newCardAndAccount() {
        clock.reset();
        accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
        cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 50000, 200000, 0)
                """, cardId, accountId);
        cardServiceAnswers(CardCheckResult.OK);
    }

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    // ── after the authorization ─────────────────────────────────────────────

    @Test
    void reversing_an_approved_payment_gives_the_money_back() {
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        assertThat(hold()).isEqualTo(20_000L);

        AuthorizationResponse response = reversals.reverse(request.transactionId());

        assertThat(response.transactionId()).isEqualTo(request.transactionId());
        assertThat(response.status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(response.refusalCode()).isNull();
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        assertThat(storedStatus(request)).isEqualTo("ANNULEE");
        assertThat(hold()).isZero();
        assertThat(balance()).isEqualTo(100_000L);
        assertThat(ledger(request)).containsExactlyInAnyOrder("DEBIT 20000", "REVERSAL 20000");
    }

    @Test
    void only_the_reversed_payment_is_given_back() {
        service.authorize(payment(10_000L));
        AuthorizationRequest cancelled = payment(20_000L);
        service.authorize(cancelled);

        reversals.reverse(cancelled.transactionId());

        assertThat(hold()).isEqualTo(10_000L);
        assertThat(spent(TODAY)).isEqualTo(10_000L);
    }

    @Test
    void the_same_reversal_three_times_gives_the_money_back_once() {
        service.authorize(payment(20_000L));                    // another payment, whose hold must stay
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);

        for (int i = 0; i < 3; i++) {
            assertThat(reversals.reverse(request.transactionId()).status()).isEqualTo(AuthorizationStatus.ANNULEE);
        }

        assertThat(hold()).isEqualTo(20_000L);
        assertThat(spent(TODAY)).isEqualTo(20_000L);
        assertThat(ledger(request)).containsExactlyInAnyOrder("DEBIT 20000", "REVERSAL 20000");
        assertThat(events(request)).hasSize(2);                 // AUTHORIZATION, then one REVERSAL
    }

    @Test
    void a_reversed_payment_no_longer_uses_the_daily_limit() {
        AuthorizationRequest first = payment(40_000L);
        service.authorize(first);
        assertThat(service.authorize(payment(40_000L)).refusalCode()).isEqualTo(RefusalCode.PLAFOND_DEPASSE);

        reversals.reverse(first.transactionId());

        assertThat(service.authorize(payment(40_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void a_reversal_after_midnight_corrects_the_day_of_the_payment() {
        clock.advance(Duration.ofHours(14).minusSeconds(1));    // 23:59:59
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        clock.advance(Duration.ofSeconds(3));                   // the next day, 00:00:02
        service.authorize(payment(5_000L));

        reversals.reverse(request.transactionId());

        assertThat(spent(TODAY)).isZero();
        assertThat(spent(TODAY.plusDays(1))).isEqualTo(5_000L);
    }

    @Test
    void the_event_says_reversal_annulee_with_the_available_money_after_it() throws Exception {
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        clock.advance(Duration.ofSeconds(3));

        reversals.reverse(request.transactionId());

        JsonNode event = events(request).stream()
                .filter(e -> e.get("type").asText().equals("REVERSAL")).findFirst().orElseThrow();
        assertThat(event.get("status").asText()).isEqualTo("ANNULEE");
        assertThat(event.get("operationId").asText()).isEqualTo(request.transactionId().toString());
        assertThat(event.get("transactionId").asText()).isEqualTo(request.transactionId().toString());
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
        assertThat(event.get("amountMinor").asLong()).isEqualTo(20_000L);
        assertThat(event.get("balanceAfterMinor").asLong()).isEqualTo(100_000L);
        assertThat(event.get("occurredAt").asText()).isEqualTo("2027-02-14T10:00:03Z");
        assertThat(event.has("refusalCode")).isFalse();
    }

    @Test
    void a_duplicate_authorization_after_the_reversal_reserves_nothing() {
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        reversals.reverse(request.transactionId());

        assertThat(service.authorize(request).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertThat(hold()).isZero();
    }

    // ── nothing to give back ────────────────────────────────────────────────

    @Test
    void reversing_a_refused_payment_moves_nothing_and_keeps_the_refusal() {
        service.authorize(payment(20_000L));
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest refused = payment(20_000L);
        service.authorize(refused);

        AuthorizationResponse response = reversals.reverse(refused.transactionId());

        assertThat(response.status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(response.refusalCode()).isNull();
        assertThat(storedStatus(refused)).isEqualTo("REFUSEE");
        assertThat(hold()).isEqualTo(20_000L);
        assertThat(ledger(refused)).isEmpty();
        assertThat(events(refused)).hasSize(1);                 // only the refusal
    }

    @Test
    void reversing_a_payment_waiting_for_its_code_kills_the_code() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        assertThat(reversals.reverse(request.transactionId()).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertThat(storedStatus(request)).isEqualTo("ANNULEE");
        assertThat(jdbc.queryForObject("SELECT code_encrypted FROM otp_challenges WHERE transaction_id = ?",
                String.class, request.transactionId())).isNull();
        // the right code typed too late pays nothing
        assertThat(service.authorize(withOtp(request)).status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(hold()).isZero();
        assertThat(ledger(request)).isEmpty();
        assertThat(events(request)).isEmpty();
    }

    // ── before the authorization ────────────────────────────────────────────

    @Test
    void a_reversal_first_then_its_authorization_reserves_nothing() {
        AuthorizationRequest request = payment(20_000L);

        assertThat(reversals.reverse(request.transactionId()).status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(reversals.reverse(request.transactionId()).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertLateAuthorizationRefused(service.authorize(request), request);
    }

    @Test
    void a_reversal_first_then_an_online_payment_creates_no_code() {
        AuthorizationRequest request = ecommerce(20_000L);
        reversals.reverse(request.transactionId());

        assertLateAuthorizationRefused(service.authorize(request), request);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM otp_challenges WHERE transaction_id = ?",
                Integer.class, request.transactionId())).isZero();
    }

    // ── at the same time ────────────────────────────────────────────────────

    @Test
    void a_reversal_during_the_card_check_wins_and_the_reservation_is_undone() {
        // the authorization has already seen "unknown transactionId" when the reversal arrives
        AuthorizationRequest request = payment(20_000L);
        cardService.behaviour = call -> {
            reversals.reverse(request.transactionId());
            return answer(CardCheckResult.OK);
        };

        assertLateAuthorizationRefused(service.authorize(request), request);
    }

    @Test
    void an_authorization_committed_while_the_reversal_is_saved_is_really_cancelled() throws Exception {
        UUID transactionId = UUID.randomUUID();
        CompletableFuture<AuthorizationResponse> reversal = transaction.execute(status -> {
            // the authorization, written but not committed: the reversal cannot see it
            jdbc.update("UPDATE accounts SET hold_cents = 20000 WHERE id = ?", accountId);
            jdbc.update("""
                    INSERT INTO authorizations (transaction_id, account_id, card_id, amount_cents, currency,
                                                merchant_id, pan_masked, status, authorization_code)
                    VALUES (?, ?, ?, 20000, 'MAD', 'M-001', ?, 'AUTORISEE', 'ABC123')
                    """, transactionId, accountId, cardId, MASKED_PAN);
            jdbc.update("""
                    INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents,
                                                created_at)
                    VALUES (?, ?, ?, 'DEBIT', 20000, '2027-02-14T10:00:00Z')
                    """, accountId, transactionId, transactionId);
            jdbc.update("INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (?, ?, 20000)",
                    cardId, TODAY);
            CompletableFuture<AuthorizationResponse> running =
                    CompletableFuture.supplyAsync(() -> reversals.reverse(transactionId));
            waitUntilSomeoneIsBlocked();                        // its insert waits for our commit
            return running;
        });

        assertThat(reversal.get(10, TimeUnit.SECONDS).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertThat(hold()).isZero();
        assertThat(spent(TODAY)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?",
                Integer.class, transactionId)).isEqualTo(2);
    }

    @Test
    void a_reversal_waits_for_another_change_of_the_payment_then_reads_the_new_status() throws Exception {
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        CompletableFuture<AuthorizationResponse> reversal = transaction.execute(status -> {
            // another reversal is at work, not committed yet
            jdbc.update("UPDATE authorizations SET status = 'ANNULEE', version = version + 1 WHERE transaction_id = ?",
                    request.transactionId());
            CompletableFuture<AuthorizationResponse> running =
                    CompletableFuture.supplyAsync(() -> reversals.reverse(request.transactionId()));
            waitUntilSomeoneIsBlocked();
            return running;
        });

        // it answers normally (no version conflict) and moves nothing: the other one gives the money back
        assertThat(reversal.get(10, TimeUnit.SECONDS).status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(hold()).isEqualTo(20_000L);
        assertThat(ledger(request)).containsExactly("DEBIT 20000");
    }

    @Test
    void a_reversal_waits_for_another_payment_on_the_account_and_keeps_its_hold() throws Exception {
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);
        CompletableFuture<AuthorizationResponse> reversal = transaction.execute(status -> {
            // another payment of 100,00 MAD is being reserved, not committed yet
            jdbc.update("UPDATE accounts SET hold_cents = hold_cents + 10000, version = version + 1 WHERE id = ?",
                    accountId);
            CompletableFuture<AuthorizationResponse> running =
                    CompletableFuture.supplyAsync(() -> reversals.reverse(request.transactionId()));
            waitUntilSomeoneIsBlocked();
            return running;
        });

        assertThat(reversal.get(10, TimeUnit.SECONDS).status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(hold()).isEqualTo(10_000L);
    }

    @Test
    void two_reversals_at_the_same_time_give_the_money_back_once() throws Exception {
        service.authorize(payment(20_000L));
        AuthorizationRequest request = payment(20_000L);
        service.authorize(request);

        runTogether(() -> reversals.reverse(request.transactionId()), () -> reversals.reverse(request.transactionId()),
                () -> reversals.reverse(request.transactionId()));

        assertThat(hold()).isEqualTo(20_000L);
        assertThat(ledger(request)).containsExactlyInAnyOrder("DEBIT 20000", "REVERSAL 20000");
    }

    @Test
    void whatever_the_order_authorization_duplicate_and_reversal_leave_nothing_reserved() throws Exception {
        for (int i = 0; i < 30; i++) {
            AuthorizationRequest request = payment(1_000L);

            runTogether(() -> service.authorize(request), () -> reversals.reverse(request.transactionId()),
                    () -> service.authorize(request), () -> reversals.reverse(request.transactionId()));

            assertThat(storedStatus(request)).isEqualTo("ANNULEE");
            assertThat(hold()).isZero();
            // the reversal came first (no line), or it cancelled a real reservation (both lines)
            assertThat(String.join(", ", ledger(request).stream().sorted().toList()))
                    .isIn("", "DEBIT 1000, REVERSAL 1000");
        }
        assertThat(balance()).isEqualTo(100_000L);
        assertThat(spent(TODAY)).isZero();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void assertLateAuthorizationRefused(AuthorizationResponse response, AuthorizationRequest request) {
        assertThat(response.status()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(response.refusalCode()).isEqualTo(RefusalCode.BANQUE_INDISPONIBLE);
        assertThat(response.authorizationCode()).isNull();
        assertThat(storedStatus(request)).isEqualTo("ANNULEE");
        assertThat(hold()).isZero();
        assertThat(spent(TODAY)).isZero();
        assertThat(ledger(request)).isEmpty();
        assertThat(events(request)).isEmpty();
    }

    @SafeVarargs
    private static void runTogether(java.util.function.Supplier<AuthorizationResponse>... calls) throws Exception {
        List<CompletableFuture<AuthorizationResponse>> running = new java.util.ArrayList<>();
        for (java.util.function.Supplier<AuthorizationResponse> call : calls) {
            running.add(CompletableFuture.supplyAsync(call));
        }
        for (CompletableFuture<AuthorizationResponse> one : running) {
            one.get(20, TimeUnit.SECONDS);
        }
    }

    private void waitUntilSomeoneIsBlocked() {
        for (int i = 0; i < 200; i++) {
            Integer blocked = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            if (blocked > 0) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        throw new AssertionError("the reversal never waited for the authorization");
    }

    private AuthorizationRequest payment(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27", "123", null,
                AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private AuthorizationRequest ecommerce(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27", "123", null,
                AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now());
    }

    private static AuthorizationRequest withOtp(AuthorizationRequest request) {
        return new AuthorizationRequest(request.transactionId(), request.amountMinor(), request.currency(),
                request.pan(), request.expiry(), request.cvv(), FakeOtpCodeGenerator.CODE, request.channel(),
                request.merchantId(), request.merchantCountry(), Instant.now());
    }

    private void cardServiceAnswers(CardCheckResult result) {
        cardService.behaviour = call -> answer(result);
    }

    private CardVerificationResponse answer(CardCheckResult result) {
        return new CardVerificationResponse(UUID.randomUUID(), result, cardId, accountId, "CLASSIC", "ACTIVE",
                MASKED_PAN, Instant.now());
    }

    private long hold() {
        return jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, accountId);
    }

    private long balance() {
        return jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, accountId);
    }

    private long spent(LocalDate day) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount_cents), 0) FROM daily_spend WHERE card_id = ? AND spend_date = ?
                """, Long.class, cardId, day);
    }

    private String storedStatus(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT status FROM authorizations WHERE transaction_id = ?", String.class,
                request.transactionId());
    }

    private List<String> ledger(AuthorizationRequest request) {
        return jdbc.queryForList("SELECT entry_type || ' ' || amount_cents FROM ledger_entries WHERE operation_id = ?",
                String.class, request.transactionId());
    }

    private List<JsonNode> events(AuthorizationRequest request) {
        return jdbc.queryForList("SELECT payload::text FROM outbox_events WHERE payload->>'transactionId' = ?",
                String.class, request.transactionId().toString()).stream().map(this::read).toList();
    }

    private JsonNode read(String payload) {
        try {
            return json.readTree(payload);
        } catch (Exception e) {
            throw new AssertionError("not JSON", e);
        }
    }
}
