package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.dto.CloseAccountRequest;
import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.exception.RefundRefusedException;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;

/**
 * CFL-130: a refund arriving once the virtual card that paid is expired. A virtual card has no account of its own:
 * it pays from the account of its parent card, and the refund goes back there, whatever the state of the card.
 * When that account is a prepaid one closed since (CFL-123), the refund follows its balance to the current account
 * that received it; paid out in cash, it is refused. Real payments, captures, closings and refunds.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class VirtualCardRefundTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService payments;
    @Autowired HoldService holds;
    @Autowired RefundService refunds;
    @Autowired AccountClosureService closures;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;
    @Autowired JdbcTemplate jdbc;

    private final UUID owner = UUID.randomUUID();
    private UUID current;     // 1 000,00
    private UUID prepaid;     // 300,00
    private UUID virtualCard;

    @BeforeEach
    void aCurrentAccountAndAPrepaidOne() {
        clock.reset();
        current = account("CHECKING", 100_000L, owner);
        prepaid = account("PREPAID", 30_000L, owner);
        virtualCard = UUID.randomUUID();
    }

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    // ── a virtual card on a current account ─────────────────────────────────

    @Test
    void the_refund_of_an_expired_virtual_card_goes_back_to_the_account_of_its_parent() {
        virtualCardOn(current);
        UUID payment = payAndCapture(20_000L);
        assertBalance(current, 80_000L);
        cardServiceSays(CardCheckResult.VIRTUAL_EXPIRED);
        assertThat(pay(100L).refusalCode()).as("the card is really expired").isEqualTo(RefusalCode.CARTE_EXPIREE);

        UUID refundId = UUID.randomUUID();
        assertThat(refund(refundId, payment, 20_000L).status()).isEqualTo(RefundResponse.Status.REMBOURSEE);

        assertBalance(current, 100_000L);
        assertThat(refundLine(refundId)).containsEntry("account_id", current).containsEntry("amount_cents", 20_000L);
        assertThat(jdbc.queryForMap("""
                SELECT payload->>'cardId' AS card, payload->>'status' AS status, payload->>'balanceAfterMinor' AS after
                FROM outbox_events WHERE payload->>'operationId' = ?
                """, refundId.toString()))
                .as("the history of the virtual card shows the refund")
                .containsEntry("card", virtualCard.toString())
                .containsEntry("status", "REMBOURSEE")
                .containsEntry("after", "100000");
    }

    @Test
    void the_refund_of_a_payment_not_captured_yet_also_comes_back() {
        virtualCardOn(current);
        UUID payment = pay(20_000L).transactionId();
        cardServiceSays(CardCheckResult.VIRTUAL_EXPIRED);

        refund(UUID.randomUUID(), payment, 20_000L);
        holds.settleCapture(payment, Money.mad(20_000L));

        assertBalance(current, 100_000L);
    }

    // ── a virtual card on a prepaid card closed since ───────────────────────

    @Test
    void the_balance_went_to_a_current_account_so_the_refund_goes_there_too() {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), current));
        assertBalance(current, 120_000L);

        UUID refundId = UUID.randomUUID();
        assertThat(refund(refundId, payment, 10_000L).status()).isEqualTo(RefundResponse.Status.REMBOURSEE);

        assertBalance(current, 130_000L);
        assertBalance(prepaid, 0L);
        assertThat(jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, prepaid))
                .as("the closed account stays closed").isEqualTo("CLOSED");
        assertThat(refundLine(refundId)).containsEntry("account_id", current)
                .containsEntry("transaction_id", payment);
    }

    @Test
    void the_same_refund_again_credits_once_and_never_more_than_the_payment() {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), current));
        UUID refundId = UUID.randomUUID();

        refund(refundId, payment, 6_000L);
        refund(refundId, payment, 6_000L);
        assertThatThrownBy(() -> refund(UUID.randomUUID(), payment, 4_001L))
                .isInstanceOf(RefundRefusedException.class);
        refund(UUID.randomUUID(), payment, 4_000L);

        assertBalance(current, 130_000L);
    }

    @Test
    void many_refunds_at_once_credit_the_current_account_exactly() throws Exception {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), current));

        List<CompletableFuture<RefundResponse>> calls = java.util.stream.IntStream.range(0, 6)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> refundOrBusy(payment))).toList();
        long credited = 0;
        for (CompletableFuture<RefundResponse> call : calls) {
            RefundResponse answer = call.get(30, TimeUnit.SECONDS);
            if (answer != null && answer.status() == RefundResponse.Status.REMBOURSEE) {
                credited += 2_000L;
            }
        }

        assertThat(credited).isLessThanOrEqualTo(10_000L);
        assertBalance(current, 120_000L + credited);
    }

    /** The current account is locked by the refund: payments on it at the same moment wait, nothing is lost. */
    @Test
    void refunds_and_payments_on_the_current_account_at_the_same_moment_leave_exact_money() throws Exception {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), current));
        UUID currentCard = UUID.randomUUID();
        limits(currentCard, current);
        cardServiceAnswers(currentCard, current, CardCheckResult.OK, "CLASSIC");

        List<CompletableFuture<Object>> calls = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> refundOrBusy(payment)));
            calls.add(CompletableFuture.supplyAsync(() -> pay(100L)));
        }
        long credited = 0;
        long reserved = 0;
        for (CompletableFuture<Object> call : calls) {
            Object answer = call.get(30, TimeUnit.SECONDS);   // an exception here = a lost update
            if (answer instanceof RefundResponse refund && refund.status() == RefundResponse.Status.REMBOURSEE) {
                credited += 2_000L;
            }
            if (answer instanceof AuthorizationResponse paid && paid.status() == AuthorizationStatus.AUTORISEE) {
                reserved += 100L;
            }
        }

        assertBalance(current, 120_000L + credited);
        assertThat(jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, current))
                .isEqualTo(reserved);
        assertThat(credited).as("at least one refund went through").isPositive();
    }

    @Test
    void paid_out_in_cash_the_refund_has_nowhere_to_go_and_is_refused() {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), null));

        assertThatThrownBy(() -> refund(UUID.randomUUID(), payment, 10_000L))
                .isInstanceOf(RefundRefusedException.class)
                .hasFieldOrPropertyWithValue("reason", RefundRefusedException.Reason.ACCOUNT_CLOSED);

        assertBalance(prepaid, 0L);
        assertBalance(current, 100_000L);
    }

    @Test
    void if_the_receiving_account_is_closed_too_the_refund_is_refused() {
        virtualCardOn(prepaid);
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(UUID.randomUUID(), current));
        jdbc.update("UPDATE accounts SET status = 'CLOSED' WHERE id = ?", current);

        assertThatThrownBy(() -> refund(UUID.randomUUID(), payment, 10_000L))
                .isInstanceOf(RefundRefusedException.class);

        assertBalance(current, 120_000L);
    }

    @Test
    void the_prepaid_card_itself_follows_the_same_rule() {
        UUID prepaidCard = UUID.randomUUID();
        limits(prepaidCard, prepaid);
        cardServiceAnswers(prepaidCard, prepaid, CardCheckResult.OK, "PREPAID");
        UUID payment = payAndCapture(10_000L);
        closures.close(prepaid, new CloseAccountRequest(prepaidCard, current));

        refund(UUID.randomUUID(), payment, 10_000L);

        assertBalance(current, 130_000L);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void virtualCardOn(UUID account) {
        limits(virtualCard, account);
        cardServiceAnswers(virtualCard, account, CardCheckResult.OK, "VIRTUAL");
    }

    private void cardServiceSays(CardCheckResult result) {
        UUID account = jdbc.queryForObject("SELECT account_id FROM card_snapshots WHERE card_id = ?", UUID.class,
                virtualCard);
        cardServiceAnswers(virtualCard, account, result, "VIRTUAL");
    }

    private void cardServiceAnswers(UUID card, UUID account, CardCheckResult result, String productType) {
        Boolean singleUse = "VIRTUAL".equals(productType) ? Boolean.FALSE : null;
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), result, card, account,
                productType, "ACTIVE", "497011******5678", Instant.now(), singleUse);
    }

    private UUID payAndCapture(long amountMinor) {
        AuthorizationResponse answer = pay(amountMinor);
        assertThat(answer.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        clock.advance(Duration.ofHours(1));
        assertThat(holds.settleCapture(answer.transactionId(), Money.mad(amountMinor)))
                .isEqualTo(HoldService.Settlement.SETTLED);
        return answer.transactionId();
    }

    private AuthorizationResponse pay(long amountMinor) {
        return payments.authorize(new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970111234565678",
                "12/27", "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now()));
    }

    private RefundResponse refund(UUID refundId, UUID payment, long amountMinor) {
        return refunds.refund(new RefundRequest(refundId, payment, amountMinor, "MAD", null, Instant.now()));
    }

    private RefundResponse refundOrBusy(UUID payment) {
        try {
            return refund(UUID.randomUUID(), payment, 2_000L);
        } catch (RefundRefusedException e) {
            return null;
        }
    }

    private UUID account(String type, long balanceCents, UUID user) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES (?, ?, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, type, balanceCents, user);
    }

    private void limits(UUID card, UUID account) {
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 500000, 0)
                """, card, account);
    }

    private void assertBalance(UUID account, long balanceCents) {
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, account))
                .isEqualTo(balanceCents);
    }

    private Map<String, Object> refundLine(UUID refundId) {
        return jdbc.queryForMap("""
                SELECT account_id, transaction_id, amount_cents FROM ledger_entries
                WHERE operation_id = ? AND entry_type = 'REFUND'
                """, refundId);
    }
}
