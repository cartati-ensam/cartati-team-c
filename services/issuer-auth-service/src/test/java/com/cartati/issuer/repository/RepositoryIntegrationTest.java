package com.cartati.issuer.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.domain.Account;
import com.cartati.issuer.domain.DailySpend;

/**
 * The repositories of CFL-74 on a real PostgreSQL: the account lock (two payments at the
 * same time cannot both read the same balance) and the sums used by the limits (rule 3).
 * Every test uses new random ids, so tests don't see each other's rows.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
class RepositoryIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AccountRepository accounts;
    @Autowired DailySpendRepository dailySpend;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    // ── Account lock (SELECT ... FOR UPDATE) ────────────────────────────────

    @Test
    void a_locked_account_makes_a_second_payment_wait() throws Exception {
        UUID accountId = insertAccount(10_000L);
        CountDownLatch firstHasLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        // payment 1 locks the account and keeps the lock until we release it
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            accounts.findByIdForUpdate(accountId).orElseThrow();
            firstHasLock.countDown();
            await(releaseFirst);
        }));
        assertThat(firstHasLock.await(10, TimeUnit.SECONDS)).isTrue();

        // payment 2 asks for the same account at the same time
        CompletableFuture<Long> second = CompletableFuture.supplyAsync(() -> tx.execute(status ->
                accounts.findByIdForUpdate(accountId).orElseThrow().getBalanceCents()));

        // it must WAIT: it cannot read the balance while payment 1 holds the lock
        Thread.sleep(500);
        assertThat(second).isNotDone();

        // payment 1 ends its transaction: payment 2 now gets the account
        releaseFirst.countDown();
        first.get(10, TimeUnit.SECONDS);
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(10_000L);
    }

    @Test
    void the_locked_read_returns_the_account() {
        UUID accountId = insertAccount(25_000L);

        Account account = tx.execute(status -> accounts.findByIdForUpdate(accountId).orElseThrow());

        assertThat(account.getBalanceCents()).isEqualTo(25_000L);
        assertThat(account.canPay(25_000L)).isTrue();
        assertThat(account.canPay(25_001L)).isFalse();
    }

    @Test
    void an_unknown_account_is_empty() {
        Optional<Account> account = tx.execute(status -> accounts.findByIdForUpdate(UUID.randomUUID()));

        assertThat(account).isEmpty();
    }

    // ── Spending (limits, rule 3) ───────────────────────────────────────────

    @Test
    void the_month_sum_adds_only_the_days_of_this_card_in_the_period() {
        UUID card = UUID.randomUUID();
        insertSpend(card, LocalDate.of(2027, 1, 31), 99_999L);   // previous month: not counted
        insertSpend(card, LocalDate.of(2027, 2, 1), 10_000L);
        insertSpend(card, LocalDate.of(2027, 2, 14), 2_500L);
        insertSpend(UUID.randomUUID(), LocalDate.of(2027, 2, 10), 50_000L);   // another card: not counted

        long month = dailySpend.sumBetween(card, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 14));

        assertThat(month).isEqualTo(12_500L);
    }

    @Test
    void the_month_sum_is_zero_when_nothing_was_spent() {
        assertThat(dailySpend.sumBetween(UUID.randomUUID(), LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 28)))
                .isZero();
    }

    @Test
    void the_day_row_is_found_by_card_and_date() {
        UUID card = UUID.randomUUID();
        LocalDate day = LocalDate.of(2027, 3, 5);
        insertSpend(card, day, 4_900L);

        assertThat(dailySpend.findById(new DailySpend.Key(card, day)))
                .hasValueSatisfying(spend -> assertThat(spend.getAmountCents()).isEqualTo(4_900L));
        assertThat(dailySpend.findById(new DailySpend.Key(card, day.plusDays(1)))).isEmpty();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private UUID insertAccount(long balanceCents) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents) VALUES ('CHECKING', ?) RETURNING id",
                UUID.class, balanceCents);
    }

    private void insertSpend(UUID cardId, LocalDate day, long amountCents) {
        jdbc.update("INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (?, ?, ?)",
                cardId, day, amountCents);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
