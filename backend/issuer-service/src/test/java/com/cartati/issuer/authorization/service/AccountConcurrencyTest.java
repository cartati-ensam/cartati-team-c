package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.dto.DepositRequest;
import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.dto.TopUpRequest;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * CFL-78: many operations on ONE account at the same time, on a real PostgreSQL. The balance and the reserved
 * money must be exact at the end, whatever the order. Each operation alone has its own test class.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class AccountConcurrencyTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService payments;
    @Autowired ReversalService reversals;
    @Autowired RefundService refunds;
    @Autowired DepositService deposits;
    @Autowired TopUpService topUps;
    @Autowired FakeCardService cardService;
    @Autowired JdbcTemplate jdbc;

    private final UUID owner = UUID.randomUUID();
    private UUID account;
    private UUID card;

    @BeforeEach
    void anAccountAndItsCard() {
        account = insertAccount("CHECKING", 0L);
        card = insertCard(account);
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), CardCheckResult.OK, card,
                account, "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
    }

    @Test
    void ten_payments_at_once_with_the_money_of_three_approve_three() throws Exception {
        setBalance(60_000L);
        List<Callable<AuthorizationResponse>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> payments.authorize(payment(20_000L)));
        }

        List<AuthorizationResponse> answers = allAtOnce(calls);

        assertThat(answers).filteredOn(a -> a.status() == AuthorizationStatus.AUTORISEE).hasSize(3);
        assertThat(answers).filteredOn(a -> a.refusalCode() == RefusalCode.SOLDE_INSUFFISANT).hasSize(7);
        assertThat(balance(account)).isEqualTo(60_000L);
        assertThat(hold(account)).isEqualTo(60_000L);
        assertThat(ledger(account, "DEBIT")).isEqualTo(60_000L);
        assertThat(jdbc.queryForObject("SELECT sum(amount_cents) FROM daily_spend WHERE card_id = ?", Long.class, card))
                .isEqualTo(60_000L);
    }

    @Test
    void ten_payments_at_once_never_spend_more_than_a_prepaid_card_holds() throws Exception {   // CFL-122
        account = insertAccount("PREPAID", 50_000L);
        card = insertCard(account);
        List<Callable<AuthorizationResponse>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> payments.authorize(payment(20_000L)));
        }

        List<AuthorizationResponse> answers = allAtOnce(calls);

        assertThat(answers).filteredOn(a -> a.status() == AuthorizationStatus.AUTORISEE).hasSize(2);
        assertThat(answers).filteredOn(a -> a.refusalCode() == RefusalCode.SOLDE_INSUFFISANT).hasSize(8);
        assertThat(balance(account)).isEqualTo(50_000L);
        assertThat(hold(account)).isEqualTo(40_000L);
    }

    @Test
    void every_kind_of_operation_at_once_leaves_an_exact_balance_and_hold() throws Exception {
        setBalance(100_000L);
        UUID prepaid = insertAccount("PREPAID", 0L);
        UUID prepaidCard = insertCard(prepaid);
        List<UUID> toReverse = approvedPayments(4, 1_500L);
        List<UUID> toRefund = approvedPayments(4, 1_200L);

        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID reversed = toReverse.get(i);
            UUID refunded = toRefund.get(i);
            calls.add(() -> payments.authorize(payment(1_000L)));
            calls.add(() -> reversals.reverse(reversed));
            calls.add(() -> refunds.refund(new RefundRequest(UUID.randomUUID(), refunded, 400L, "MAD", null,
                    Instant.now())));
            calls.add(() -> deposits.deposit(UUID.randomUUID(), account, UUID.randomUUID().toString(),
                    new DepositRequest(2_000L, "MAD", null)));
            calls.add(() -> topUps.topUp(owner, prepaidCard, UUID.randomUUID(),
                    new TopUpRequest(account, 3_000L, "MAD")));
        }
        List<Object> answers = allAtOnce(calls);

        assertThat(answers).filteredOn(AuthorizationResponse.class::isInstance)
                .extracting(a -> ((AuthorizationResponse) a).status())
                .containsOnly(AuthorizationStatus.AUTORISEE, AuthorizationStatus.ANNULEE);
        assertThat(answers).filteredOn(RefundResponse.class::isInstance)
                .extracting(a -> ((RefundResponse) a).status())
                .containsOnly(RefundResponse.Status.REMBOURSEE);
        assertThat(balance(account)).as("100 000 + 4 refunds of 400 + 4 deposits of 2 000 − 4 top-ups of 3 000")
                .isEqualTo(97_600L);
        assertThat(hold(account)).as("4 payments of 1 200 and 4 of 1 000; the 4 of 1 500 are cancelled")
                .isEqualTo(8_800L);
        assertThat(balance(prepaid)).isEqualTo(12_000L);

        // the ledger tells the same story as the account
        assertThat(balance(account)).isEqualTo(100_000L + ledger(account, "DEPOSIT") + ledger(account, "REFUND")
                - ledger(account, "TOPUP_DEBIT"));
        assertThat(hold(account)).isEqualTo(ledger(account, "DEBIT") - ledger(account, "REVERSAL"));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Every call starts at the same moment, each in its own thread. An exception in a call fails the test. */
    private static <T> List<T> allAtOnce(List<Callable<T>> calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<T>> running = new ArrayList<>();
            for (Callable<T> call : calls) {
                running.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    return call.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<T> answers = new ArrayList<>();
            for (Future<T> one : running) {
                answers.add(one.get(60, TimeUnit.SECONDS));
            }
            return answers;
        } finally {
            threads.shutdownNow();
        }
    }

    private List<UUID> approvedPayments(int count, long amountMinor) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            AuthorizationResponse answer = payments.authorize(payment(amountMinor));
            assertThat(answer.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
            ids.add(answer.transactionId());
        }
        return ids;
    }

    private static AuthorizationRequest payment(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27", "123",
                null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private UUID insertAccount(String type, long balanceCents) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES (?, ?, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, type, balanceCents, owner);
    }

    private UUID insertCard(UUID itsAccount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 1000000, 0)
                """, id, itsAccount);
        return id;
    }

    private void setBalance(long cents) {
        jdbc.update("UPDATE accounts SET balance_cents = ? WHERE id = ?", cents, account);
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, id);
    }

    private long hold(UUID id) {
        return jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, id);
    }

    private long ledger(UUID id, String type) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(amount_cents), 0) FROM ledger_entries WHERE account_id = ? AND entry_type = ?
                """, Long.class, id, type);
    }
}
