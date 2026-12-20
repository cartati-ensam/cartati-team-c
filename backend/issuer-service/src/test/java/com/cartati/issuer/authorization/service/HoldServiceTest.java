package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationRequest.Channel;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.exception.RefundRefusedException;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.service.HoldService.Settlement;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.LogCapture;
import com.cartati.issuer.authorization.support.Secrets;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-159: a captured payment is really debited, a payment never captured gives its money back. Real payments,
 * reversals and refunds on a real PostgreSQL. The account starts with 1 000,00 MAD.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class HoldServiceTest {

    private static final String PAN = "4970101234561234";
    private static final Duration EIGHT_DAYS = Duration.ofDays(8);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired HoldService holds;
    @Autowired AuthorizationService payments;
    @Autowired ReversalService reversals;
    @Autowired RefundService refunds;
    @Autowired CardOperationPublisher publisher;
    @Autowired TransactionTemplate transaction;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private UUID account;
    private UUID card;

    @BeforeEach
    void anAccountWith1000() {
        clock.reset();
        useAccount("CHECKING");
    }

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    // ── a captured payment ──────────────────────────────────────────────────

    @Test
    void a_captured_payment_leaves_the_balance_and_the_hold_and_the_available_money_does_not_move() {
        UUID payment = pay(20_000L);
        assertMoney(100_000L, 20_000L);

        assertThat(settle(payment, 20_000L)).isEqualTo(Settlement.SETTLED);

        assertMoney(80_000L, 0L);                       // available: 800 before and after
        assertThat(ledger(payment)).containsExactly("CAPTURE 20000", "DEBIT 20000");
        assertThat(status(payment)).isEqualTo("AUTORISEE");
        assertThat(spent()).isEqualTo(20_000L);
        assertThat(events(payment)).as("only the payment itself: nothing new for the cardholder").hasSize(1);
    }

    @Test
    void a_partial_capture_debits_its_amount_and_gives_the_rest_back() {
        UUID payment = pay(20_000L);
        clock.advance(Duration.ofDays(1));

        assertThat(settle(payment, 15_000L)).isEqualTo(Settlement.SETTLED);

        assertMoney(85_000L, 0L);
        assertThat(ledger(payment)).containsExactly("CAPTURE 15000", "DEBIT 20000", "RELEASE 5000");
        assertThat(spent()).as("taken back from the day of the payment").isEqualTo(15_000L);
        JsonNode event = events(payment).get(1);
        assertReleaseEvent(event, payment, 5_000L, 85_000L);
        assertThat(Instant.parse(event.get("occurredAt").asText())).isEqualTo(clock.instant());
    }

    @Test
    void the_same_capture_read_again_debits_once() {
        UUID whole = pay(20_000L);
        UUID partial = pay(10_000L);

        for (int i = 0; i < 3; i++) {
            Settlement expected = i == 0 ? Settlement.SETTLED : Settlement.ALREADY_SETTLED;
            assertThat(settle(whole, 20_000L)).isEqualTo(expected);
            assertThat(settle(partial, 4_000L)).isEqualTo(expected);
        }

        assertThat(Settlement.ALREADY_SETTLED.isRefused()).isFalse();
        assertMoney(76_000L, 0L);
        assertThat(events(partial)).hasSize(2);
    }

    @Test
    void only_the_captured_payment_is_debited() {
        UUID captured = pay(20_000L);
        pay(30_000L);

        settle(captured, 20_000L);

        assertMoney(80_000L, 30_000L);
    }

    @Test
    void a_prepaid_card_can_be_spent_to_zero_then_captured() {   // V8: balance and hold go down together
        useAccount("PREPAID");
        UUID payment = pay(100_000L);

        assertThat(settle(payment, 100_000L)).isEqualTo(Settlement.SETTLED);

        assertMoney(0L, 0L);
    }

    // ── refused captures: nothing moves ─────────────────────────────────────

    @Test
    void a_capture_above_the_authorized_amount_is_refused() {
        UUID payment = pay(20_000L);

        assertRefused(settle(payment, 20_001L), Settlement.ABOVE_AUTHORIZED_AMOUNT);

        assertMoney(100_000L, 20_000L);
        assertThat(ledger(payment)).containsExactly("DEBIT 20000");
        assertThat(settle(payment, 20_000L)).as("the right line still passes").isEqualTo(Settlement.SETTLED);
    }

    @Test
    void an_unknown_payment_is_refused() {
        assertRefused(settle(UUID.randomUUID(), 100L), Settlement.UNKNOWN_PAYMENT);
    }

    @Test
    void a_payment_never_approved_is_refused() {
        AuthorizationRequest tooMuch = request(100_001L, Channel.TERMINAL);
        payments.authorize(tooMuch);
        AuthorizationRequest waitingForItsCode = request(100L, Channel.ECOMMERCE);
        payments.authorize(waitingForItsCode);

        assertRefused(settle(tooMuch.transactionId(), 100_001L), Settlement.NOT_APPROVED);
        assertRefused(settle(waitingForItsCode.transactionId(), 100L), Settlement.NOT_APPROVED);
        assertMoney(100_000L, 0L);
    }

    @Test
    void a_reversed_payment_is_refused_even_if_the_reversal_came_first() {
        UUID payment = pay(20_000L);
        reversals.reverse(payment);
        UUID neverReceived = UUID.randomUUID();
        reversals.reverse(neverReceived);

        assertRefused(settle(payment, 20_000L), Settlement.REVERSED);
        assertRefused(settle(neverReceived, 20_000L), Settlement.REVERSED);
        assertMoney(100_000L, 0L);
    }

    @Test
    void another_currency_or_another_amount_for_a_settled_capture_is_refused() {
        UUID payment = pay(20_000L);
        assertRefused(holds.settleCapture(payment, Money.ofMinor(20_000L, "EUR")), Settlement.OTHER_CURRENCY);
        settle(payment, 15_000L);

        assertRefused(settle(payment, 20_000L), Settlement.OTHER_AMOUNT);
        assertMoney(85_000L, 0L);
    }

    @Test
    void an_amount_that_is_not_positive_is_a_programming_error() {
        UUID payment = pay(20_000L);

        assertThatThrownBy(() -> settle(payment, 0L)).isInstanceOf(IllegalArgumentException.class);
        assertMoney(100_000L, 20_000L);
    }

    // ── after the capture: refund and reversal ──────────────────────────────

    @Test
    void a_refund_after_the_capture_brings_the_balance_back_to_its_starting_value() {
        UUID payment = pay(20_000L);
        settle(payment, 20_000L);

        assertThat(refund(payment, 20_000L).status()).isEqualTo(RefundResponse.Status.REMBOURSEE);

        assertMoney(100_000L, 0L);
    }

    @Test
    void a_refund_before_the_capture_gives_the_same_result() {
        UUID payment = pay(20_000L);
        refund(payment, 5_000L);

        assertThat(settle(payment, 20_000L)).isEqualTo(Settlement.SETTLED);
        refund(payment, 15_000L);

        assertMoney(100_000L, 0L);
        assertThatThrownBy(() -> refund(payment, 1L)).isInstanceOf(RefundRefusedException.class);
    }

    @Test
    void a_partial_capture_is_refunded_up_to_the_captured_amount() {
        UUID payment = pay(20_000L);
        settle(payment, 15_000L);

        assertThatThrownBy(() -> refund(payment, 15_001L)).isInstanceOf(RefundRefusedException.class);
        refund(payment, 15_000L);

        assertMoney(100_000L, 0L);
    }

    @Test
    void a_reversal_after_the_capture_moves_nothing() {
        UUID payment = pay(20_000L);
        pay(30_000L);   // another reservation, which a wrong release could take
        settle(payment, 20_000L);

        reversals.reverse(payment);

        assertMoney(80_000L, 30_000L);
        assertThat(ledger(payment)).containsExactly("CAPTURE 20000", "DEBIT 20000");
        assertThat(events(payment)).hasSize(1);
    }

    // ── a payment never captured ────────────────────────────────────────────

    @Test
    void a_payment_never_captured_gives_its_money_back_once() {
        UUID payment = pay(20_000L);
        clock.advance(EIGHT_DAYS);

        assertThat(holds.releaseExpired()).isPositive();
        assertThat(holds.releaseExpired()).isZero();

        assertMoney(100_000L, 0L);
        assertThat(ledger(payment)).containsExactly("DEBIT 20000", "RELEASE 20000");
        assertThat(status(payment)).isEqualTo("ANNULEE");
        assertThat(spent()).as("the purchase never took place").isZero();
        assertThat(events(payment)).hasSize(2);
        assertReleaseEvent(events(payment).get(1), payment, 20_000L, 100_000L);
    }

    @Test
    void a_reservation_is_kept_for_7_days() {
        UUID payment = pay(20_000L);

        clock.advance(Duration.ofDays(7).minusSeconds(1));
        holds.releaseExpired();
        assertMoney(100_000L, 20_000L);

        clock.advance(Duration.ofSeconds(2));
        holds.releaseExpired();
        assertMoney(100_000L, 0L);
        assertThat(status(payment)).isEqualTo("ANNULEE");
    }

    @Test
    void a_capture_or_a_refund_after_the_release_is_refused() {
        UUID payment = pay(20_000L);
        clock.advance(EIGHT_DAYS);
        holds.releaseExpired();

        assertRefused(settle(payment, 20_000L), Settlement.RELEASED);
        assertThatThrownBy(() -> refund(payment, 100L)).isInstanceOf(RefundRefusedException.class);
        assertMoney(100_000L, 0L);
    }

    @Test
    void a_reversal_after_the_release_does_nothing_again() {   // asked by P6
        UUID payment = pay(20_000L);
        clock.advance(EIGHT_DAYS);
        holds.releaseExpired();
        pay(30_000L);

        assertThat(reversals.reverse(payment).status()).isEqualTo(AuthorizationStatus.ANNULEE);

        assertMoney(100_000L, 30_000L);
        assertThat(ledger(payment)).containsExactly("DEBIT 20000", "RELEASE 20000");
        assertThat(events(payment)).hasSize(2);
    }

    @Test
    void a_captured_refunded_or_reversed_payment_is_never_released() {
        UUID captured = pay(1_000L);
        settle(captured, 1_000L);
        UUID partlyCaptured = pay(2_000L);
        settle(partlyCaptured, 1_500L);
        UUID refunded = pay(4_000L);       // its capture is still to come
        refund(refunded, 4_000L);
        UUID reversed = pay(8_000L);
        reversals.reverse(reversed);
        clock.advance(EIGHT_DAYS);

        holds.releaseExpired();

        assertMoney(101_500L, 4_000L);     // 1 000 − 10 − 15 + 40, and the 40 still reserved
        assertThat(settle(refunded, 4_000L)).isEqualTo(Settlement.SETTLED);
        assertMoney(97_500L, 0L);
    }

    @Test
    void one_reservation_that_fails_does_not_stop_the_others() {
        UUID broken = pay(20_000L);
        jdbc.update("UPDATE accounts SET hold_cents = 0 WHERE id = ?", account);   // a wrong account
        UUID brokenAccount = account;
        clock.advance(Duration.ofSeconds(1));
        useAccount("CHECKING");
        pay(30_000L);
        clock.advance(EIGHT_DAYS);
        try {
            assertThat(holds.releaseExpired()).isPositive();

            assertMoney(100_000L, 0L);
            assertThat(status(broken)).as("everything rolled back").isEqualTo("AUTORISEE");
            assertThat(ledger(broken)).containsExactly("DEBIT 20000");
        } finally {
            jdbc.update("UPDATE accounts SET hold_cents = 20000 WHERE id = ?", brokenAccount);
            holds.releaseExpired();
        }
    }

    // ── transactions and locks ──────────────────────────────────────────────

    /** The batch may have its own long transaction: the account is free again after each line, and stays settled. */
    @Test
    void each_capture_has_its_own_transaction_even_inside_the_one_of_the_caller() {
        UUID payment = pay(20_000L);

        transaction.executeWithoutResult(status -> {
            assertThat(settle(payment, 20_000L)).isEqualTo(Settlement.SETTLED);
            assertThat(isFree(account)).as("a payment can use the account during the batch").isTrue();
            status.setRollbackOnly();
        });

        assertMoney(80_000L, 0L);
        assertThat(settle(payment, 20_000L)).isEqualTo(Settlement.ALREADY_SETTLED);
    }

    @Test
    void the_event_cannot_be_written_outside_the_transaction_of_the_release() {
        assertThatThrownBy(() -> publisher.reservationReleased(null, null, null))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void the_same_capture_many_times_at_once_debits_once() throws Exception {
        UUID payment = pay(20_000L);
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> settle(payment, 15_000L));
        }

        List<Object> answers = allAtOnce(calls);

        assertThat(answers).filteredOn(Settlement.SETTLED::equals).hasSize(1);
        assertThat(answers).filteredOn(Settlement.ALREADY_SETTLED::equals).hasSize(7);
        assertMoney(85_000L, 0L);
        assertThat(events(payment)).hasSize(2);
    }

    /**
     * The job has its list and waits for the oldest payment. Meanwhile the others are captured, reversed and
     * refunded: it must see it, otherwise it would take the money of the last reservation.
     */
    @Test
    void the_release_checks_each_payment_again_once_it_has_the_lock() throws Exception {
        UUID oldest = pay(100L);
        clock.advance(Duration.ofSeconds(1));
        UUID captured = pay(1_000L);
        UUID reversed = pay(2_000L);
        UUID refunded = pay(4_000L);
        clock.advance(EIGHT_DAYS);
        pay(30_000L);

        CompletableFuture<Integer> job = transaction.execute(status -> {
            jdbc.queryForList("SELECT 1 FROM authorizations WHERE transaction_id = ? FOR UPDATE", oldest);
            CompletableFuture<Integer> running = CompletableFuture.supplyAsync(holds::releaseExpired);
            waitUntilSomeoneWaitsForALock();
            CompletableFuture.runAsync(() -> {
                settle(captured, 1_000L);
                reversals.reverse(reversed);
                refund(refunded, 4_000L);
            }).join();
            return running;
        });

        job.get(60, TimeUnit.SECONDS);

        assertThat(ledger(oldest)).containsExactly("DEBIT 100", "RELEASE 100");
        assertMoney(103_000L, 34_000L);    // 1 000 − 10 + 40; still reserved: 40 and 300
        assertThat(ledger(captured)).containsExactly("CAPTURE 1000", "DEBIT 1000");
        assertThat(ledger(reversed)).containsExactly("DEBIT 2000", "REVERSAL 2000");
        assertThat(ledger(refunded)).containsExactly("DEBIT 4000");
    }

    /** Whoever wins, the payment ends once: debited, or given back. */
    @RepeatedTest(5)
    void a_capture_a_release_and_a_reversal_at_once_end_the_reservation_once() throws Exception {
        UUID payment = pay(20_000L);
        clock.advance(EIGHT_DAYS);
        pay(1L);   // another reservation on the account, too recent to be released

        List<Object> answers = allAtOnce(List.of(
                () -> settle(payment, 20_000L),
                () -> holds.releaseExpired(),
                () -> holds.releaseExpired(),
                () -> reversals.reverse(payment)));

        boolean captured = answers.get(0) == Settlement.SETTLED;
        assertMoney(captured ? 80_000L : 100_000L, 1L);
        assertThat(ledger(payment)).hasSize(2);
        assertThat(events(payment)).hasSize(captured ? 1 : 2);
    }

    // ── logs ────────────────────────────────────────────────────────────────

    @Test
    void no_card_number_nor_cvv_in_the_most_talkative_logs() {
        try (LogCapture logs = LogCapture.startWithDebug()) {
            UUID partial = pay(20_000L);
            settle(partial, 15_000L);
            settle(partial, 20_000L);
            pay(100L);
            clock.advance(EIGHT_DAYS);
            holds.releaseExpired();

            assertThat(logs.text()).contains("OTHER_AMOUNT")
                    .doesNotContain(PAN)
                    .doesNotContainPattern(Secrets.alone("987"));
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private Settlement settle(UUID payment, long amountMinor) {
        return holds.settleCapture(payment, Money.mad(amountMinor));
    }

    private static void assertRefused(Settlement answer, Settlement expected) {
        assertThat(answer).isEqualTo(expected);
        assertThat(answer.isRefused()).isTrue();
    }

    private RefundResponse refund(UUID payment, long amountMinor) {
        return refunds.refund(new RefundRequest(UUID.randomUUID(), payment, amountMinor, "MAD", null, Instant.now()));
    }

    private UUID pay(long amountMinor) {
        AuthorizationResponse answer = payments.authorize(request(amountMinor, Channel.TERMINAL));
        assertThat(answer.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        return answer.transactionId();
    }

    private static AuthorizationRequest request(long amountMinor, Channel channel) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", PAN, "12/27", "987", null, channel,
                "M-001", "MA", Instant.now());
    }

    private void useAccount(String type) {
        account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES (?, 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class, type);
        card = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 0)
                """, card, account);
        UUID itsCard = card;
        UUID itsAccount = account;
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), CardCheckResult.OK, itsCard,
                itsAccount, "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
    }

    private void assertMoney(long balanceCents, long holdCents) {
        assertThat(jdbc.queryForMap("SELECT balance_cents, hold_cents FROM accounts WHERE id = ?", account))
                .containsEntry("balance_cents", balanceCents)
                .containsEntry("hold_cents", holdCents);
    }

    /** "TYPE amount" of each line of the payment, in alphabetical order; refunds have another operation_id. */
    private List<String> ledger(UUID payment) {
        return jdbc.queryForList("""
                SELECT entry_type || ' ' || amount_cents FROM ledger_entries
                WHERE operation_id = ? ORDER BY entry_type
                """, String.class, payment);
    }

    private String status(UUID payment) {
        return jdbc.queryForObject("SELECT status FROM authorizations WHERE transaction_id = ?", String.class, payment);
    }

    private long spent() {
        return jdbc.queryForObject("SELECT sum(amount_cents) FROM daily_spend WHERE card_id = ?", Long.class, card);
    }

    /** The events of the payment, its authorization first. */
    private List<JsonNode> events(UUID payment) {
        return jdbc.queryForList("""
                SELECT payload::text FROM outbox_events WHERE payload->>'operationId' = ? ORDER BY payload->>'type'
                """, String.class, payment.toString()).stream().map(this::read).toList();
    }

    private static void assertReleaseEvent(JsonNode event, UUID payment, long amount, long availableAfter) {
        assertThat(event.get("type").asText()).isEqualTo("REVERSAL");
        assertThat(event.get("status").asText()).isEqualTo("ANNULEE");
        assertThat(event.get("operationId").asText()).isEqualTo(payment.toString());
        assertThat(event.get("transactionId").asText()).isEqualTo(payment.toString());
        assertThat(event.get("amountMinor").asLong()).isEqualTo(amount);
        assertThat(event.get("currency").asText()).isEqualTo("MAD");
        assertThat(event.get("merchantId").asText()).isEqualTo("M-001");
        assertThat(event.get("balanceAfterMinor").asLong()).isEqualTo(availableAfter);
    }

    private JsonNode read(String payload) {
        try {
            return json.readTree(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Can another connection lock this account right now? Asked from a thread outside the current transaction. */
    private boolean isFree(UUID id) {
        return CompletableFuture.supplyAsync(() -> !jdbc.queryForList(
                "SELECT id FROM accounts WHERE id = ? FOR UPDATE SKIP LOCKED", id).isEmpty()).join();
    }

    private void waitUntilSomeoneWaitsForALock() {
        Instant limit = Instant.now().plusSeconds(30);
        while (jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Long.class) == 0) {
            assertThat(Instant.now()).as("the job never waited").isBefore(limit);
            Thread.onSpinWait();
        }
    }

    private static List<Object> allAtOnce(List<Callable<Object>> calls) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<Object>> running = new ArrayList<>();
            for (Callable<Object> call : calls) {
                running.add(threads.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            List<Object> answers = new ArrayList<>();
            for (Future<Object> one : running) {
                answers.add(one.get(60, TimeUnit.SECONDS));
            }
            return answers;
        } finally {
            threads.shutdownNow();
        }
    }
}
