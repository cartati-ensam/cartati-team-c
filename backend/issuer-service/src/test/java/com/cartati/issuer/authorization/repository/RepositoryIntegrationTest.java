package com.cartati.issuer.authorization.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.DailySpend;
import com.cartati.issuer.authorization.domain.OtpChallenge;

import jakarta.persistence.TransactionRequiredException;

/**
 * The repositories on a real PostgreSQL: the account lock (two payments at the
 * same time cannot both read the same balance), the sums used by the limits (rule 3)
 * and the storage of the one-time codes (CFL-81).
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

    /** A fake hash: these tests only check the storage, the real HMAC comes with OtpService. */
    private static final String HASH = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");

    @Autowired AccountRepository accounts;
    @Autowired AuthorizationRepository authorizations;
    @Autowired DailySpendRepository dailySpend;
    @Autowired OtpChallengeRepository otpChallenges;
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
                accounts.findByIdForUpdate(accountId).orElseThrow().balance().amountMinor()));

        // it must WAIT: it cannot read the balance while payment 1 holds the lock
        Thread.sleep(500);
        assertThat(second).isNotDone();

        // payment 1 ends its transaction: payment 2 now gets the account
        releaseFirst.countDown();
        first.get(10, TimeUnit.SECONDS);
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(10_000L);
    }

    /** CFL-78: a forgotten transaction is an error, never a lock that protects nothing. */
    @Test
    void locking_without_a_transaction_is_refused() {
        UUID accountId = insertAccount(10_000L);

        assertThatThrownBy(() -> accounts.findByIdForUpdate(accountId))
                .hasRootCauseInstanceOf(TransactionRequiredException.class);
        assertThatThrownBy(() -> authorizations.findByIdForUpdate(UUID.randomUUID()))
                .hasRootCauseInstanceOf(TransactionRequiredException.class);
    }

    @Test
    void the_locked_read_returns_the_account() {
        UUID accountId = insertAccount(25_000L);

        Account account = tx.execute(status -> accounts.findByIdForUpdate(accountId).orElseThrow());

        assertThat(account.balance()).isEqualTo(Money.mad(25_000L));
        assertThat(account.canPay(Money.mad(25_000L))).isTrue();
        assertThat(account.canPay(Money.mad(25_001L))).isFalse();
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

    // ── One-time codes (CFL-81) ─────────────────────────────────────────────

    @Test
    void a_challenge_is_saved_and_found_again_by_its_transaction() {
        UUID transactionId = insertOtpRequiredAuthorization();
        Instant expiresAt = NOW.plusSeconds(300);

        otpChallenges.saveAndFlush(OtpChallenge.create(transactionId, HASH, expiresAt, NOW));

        Optional<OtpChallenge> found = otpChallenges.findByTransactionId(transactionId);
        assertThat(found).hasValueSatisfying(challenge -> {
            assertThat(challenge.getId()).isNotNull();
            assertThat(challenge.getCodeHash()).isEqualTo(HASH);
            assertThat(challenge.getAttempts()).isZero();
            assertThat(challenge.getExpiresAt()).isEqualTo(expiresAt);
            assertThat(challenge.toString()).doesNotContain(HASH);
        });
    }

    @Test
    void a_payment_without_challenge_has_none() {
        assertThat(otpChallenges.findByTransactionId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void three_wrong_attempts_are_kept_and_the_database_refuses_a_fourth() {
        UUID transactionId = insertOtpRequiredAuthorization();
        UUID id = otpChallenges.saveAndFlush(
                OtpChallenge.create(transactionId, HASH, NOW.plusSeconds(300), NOW)).getId();

        for (int i = 0; i < 3; i++) {
            tx.executeWithoutResult(status -> otpChallenges.findById(id).orElseThrow().recordFailedAttempt());
        }
        assertThat(otpChallenges.findById(id).orElseThrow().getAttempts()).isEqualTo(3);

        // even if the Java code forgot the limit, CHECK (attempts BETWEEN 0 AND 3) stops it
        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                otpChallenges.findById(id).orElseThrow().recordFailedAttempt()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(otpChallenges.findById(id).orElseThrow().getAttempts()).isEqualTo(3);
    }

    @Test
    void a_challenge_needs_an_existing_authorization() {
        OtpChallenge orphan = OtpChallenge.create(UUID.randomUUID(), HASH, NOW.plusSeconds(300), NOW);

        // foreign key to authorizations: the authorization and its challenge are saved together
        assertThatThrownBy(() -> otpChallenges.saveAndFlush(orphan))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private UUID insertOtpRequiredAuthorization() {
        UUID transactionId = UUID.randomUUID();
        jdbc.update("INSERT INTO authorizations (transaction_id, amount_cents, currency, status, otp_required) "
                + "VALUES (?, 12500, 'MAD', 'OTP_REQUIRED', TRUE)", transactionId);
        return transactionId;
    }

    private UUID insertAccount(long balanceCents) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id) VALUES ('CHECKING', ?, gen_random_uuid(), gen_random_uuid()) RETURNING id",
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
