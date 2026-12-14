package com.cartati.issuer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.client.CardServiceClient;
import com.cartati.issuer.domain.AuthorizationStatus;
import com.cartati.issuer.domain.RefusalCode;
import com.cartati.issuer.dto.AuthorizationRequest;
import com.cartati.issuer.dto.AuthorizationResponse;
import com.cartati.issuer.dto.CardCheckResult;
import com.cartati.issuer.dto.CardVerificationRequest;
import com.cartati.issuer.dto.CardVerificationResponse;
import com.cartati.issuer.exception.AuthorizationConflictException;
import com.cartati.issuer.exception.CardServiceUnavailableException;

/**
 * The decision of CFL-74 on a real PostgreSQL, with card-service replaced by a hand-written fake
 * (no Mockito: it does not run on the Java 25 used on some machines).
 * "Today" is fixed at 2027-02-14 (UTC). Each test creates its own account and card.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
class AuthorizationServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 2, 14);
    private static final String MASKED_PAN = "497010******1234";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        }

        @Bean
        @Primary
        FakeCardService fakeCardService() {
            return new FakeCardService();
        }
    }

    /** Replaces the real HTTP client: answers what the test chose, and counts the calls. */
    static class FakeCardService extends CardServiceClient {

        volatile Function<CardVerificationRequest, CardVerificationResponse> behaviour;
        final AtomicInteger calls = new AtomicInteger();

        FakeCardService() {
            super(null);
        }

        @Override
        public CardVerificationResponse verify(CardVerificationRequest request) {
            calls.incrementAndGet();
            return behaviour.apply(request);
        }
    }

    @Autowired AuthorizationService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;

    private UUID accountId;
    private UUID cardId;

    /** A classic card with 1 000,00 MAD, daily limit 500,00 MAD, monthly limit 2 000,00 MAD. */
    @BeforeEach
    void newCardAndAccount() {
        accountId = insertAccount(100_000L);
        cardId = UUID.randomUUID();
        insertLimits(cardId, accountId, 50_000L, 200_000L);
        cardService.calls.set(0);
        cardServiceAnswers(CardCheckResult.OK);
    }

    // ── the 4 rules ─────────────────────────────────────────────────────────

    @Test
    void a_good_card_with_money_and_room_in_its_limits_is_approved() {
        AuthorizationRequest request = request(20_000L);

        AuthorizationResponse response = service.authorize(request);

        assertThat(response.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(response.refusalCode()).isNull();
        assertThat(response.authorizationCode()).matches("^[A-Z0-9]{6}$");
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        assertThat(storedStatus(request)).isEqualTo("AUTORISEE");
    }

    @Test
    void a_blocked_card_is_never_accepted() {
        cardServiceAnswers(CardCheckResult.BLOCKED);

        AuthorizationResponse response = service.authorize(request(100L));

        assertRefused(response, RefusalCode.CARTE_BLOQUEE);
    }

    @Test
    void an_unknown_card_is_refused_and_recorded_without_card() {
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(),
                CardCheckResult.UNKNOWN_CARD, null, null, null, null, null, Instant.now());
        AuthorizationRequest request = request(100L);

        AuthorizationResponse response = service.authorize(request);

        assertRefused(response, RefusalCode.CARTE_INCONNUE);
        assertThat(jdbc.queryForObject("SELECT card_id FROM authorizations WHERE transaction_id = ?",
                UUID.class, request.transactionId())).isNull();
    }

    @Test
    void a_wrong_cvv_is_refused() {
        cardServiceAnswers(CardCheckResult.CVV_MISMATCH);

        assertRefused(service.authorize(request(100L)), RefusalCode.CVV_INVALIDE);
    }

    @Test
    void card_service_down_means_refused_never_accepted() {
        cardService.behaviour = call -> {
            throw new CardServiceUnavailableException("timeout");
        };

        assertRefused(service.authorize(request(100L)), RefusalCode.BANQUE_INDISPONIBLE);
    }

    @Test
    void the_daily_limit_is_respected() {
        insertSpend(cardId, TODAY, 40_000L);          // 400 already spent today, limit 500

        assertRefused(service.authorize(request(20_000L)), RefusalCode.PLAFOND_DEPASSE);
    }

    @Test
    void the_daily_limit_can_be_reached_exactly() {
        insertSpend(cardId, TODAY, 40_000L);

        assertThat(service.authorize(request(10_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void the_monthly_limit_is_respected() {
        insertSpend(cardId, TODAY.withDayOfMonth(1), 190_000L);   // 1 900 this month, limit 2 000

        assertRefused(service.authorize(request(20_000L)), RefusalCode.PLAFOND_DEPASSE);
    }

    @Test
    void last_month_spending_does_not_count() {
        insertSpend(cardId, TODAY.withDayOfMonth(1).minusDays(1), 190_000L);   // 31 January

        assertThat(service.authorize(request(20_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void not_enough_money_is_refused() {
        UUID poorAccount = insertAccount(5_000L);
        UUID poorCard = UUID.randomUUID();
        insertLimits(poorCard, poorAccount, 50_000L, 200_000L);
        cardServiceAnswers(CardCheckResult.OK, poorCard, poorAccount);

        assertRefused(service.authorize(request(5_001L)), RefusalCode.SOLDE_INSUFFISANT);
    }

    @Test
    void the_whole_balance_can_be_spent() {
        UUID account = insertAccount(5_000L);
        UUID card = UUID.randomUUID();
        insertLimits(card, account, 50_000L, 200_000L);
        cardServiceAnswers(CardCheckResult.OK, card, account);

        assertThat(service.authorize(request(5_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void unknown_limits_are_refused() {
        UUID cardWithoutLimits = UUID.randomUUID();
        cardServiceAnswers(CardCheckResult.OK, cardWithoutLimits, accountId);

        assertRefused(service.authorize(request(100L)), RefusalCode.BANQUE_INDISPONIBLE);
    }

    @Test
    void an_unknown_account_is_refused() {
        cardServiceAnswers(CardCheckResult.OK, cardId, UUID.randomUUID());

        assertRefused(service.authorize(request(100L)), RefusalCode.BANQUE_INDISPONIBLE);
    }

    // ── duplicates ──────────────────────────────────────────────────────────

    @Test
    void the_same_request_twice_gets_the_same_answer_and_is_decided_once() {
        AuthorizationRequest request = request(20_000L);

        AuthorizationResponse first = service.authorize(request);
        AuthorizationResponse second = service.authorize(request);

        assertThat(second.status()).isEqualTo(first.status());
        assertThat(second.authorizationCode()).isEqualTo(first.authorizationCode());
        assertThat(cardService.calls).hasValue(1);              // card-service asked only once
        assertThat(rows(request)).isEqualTo(1);
    }

    @Test
    void a_duplicate_refusal_stays_a_refusal() {
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest request = request(100L);
        service.authorize(request);

        cardServiceAnswers(CardCheckResult.OK);                 // even if the card is unblocked meanwhile
        assertRefused(service.authorize(request), RefusalCode.CARTE_BLOQUEE);
    }

    @Test
    void the_same_transaction_id_with_another_amount_is_a_conflict() {
        AuthorizationRequest request = request(20_000L);
        service.authorize(request);

        AuthorizationRequest other = new AuthorizationRequest(request.transactionId(), 99_999L, "MAD",
                request.pan(), request.expiry(), request.cvv(), null, request.channel(), request.merchantId(),
                null, Instant.now());

        assertThatThrownBy(() -> service.authorize(other)).isInstanceOf(AuthorizationConflictException.class);
        assertThat(storedAmount(request)).isEqualTo(20_000L);   // the stored decision is unchanged
    }

    @Test
    void an_authorization_arriving_after_its_reversal_is_never_accepted() {
        AuthorizationRequest request = request(20_000L);
        jdbc.update("INSERT INTO authorizations (transaction_id, status) VALUES (?, 'ANNULEE')",
                request.transactionId());

        AuthorizationResponse response = service.authorize(request);

        assertThat(response.status()).isEqualTo(AuthorizationStatus.ANNULEE);
        assertThat(cardService.calls).hasValue(0);
    }

    @Test
    void two_identical_requests_at_the_same_time_give_one_decision() throws Exception {
        // card-service is slow, so both requests pass the "already seen?" check before any save
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer(cardId, accountId);
        };
        AuthorizationRequest request = request(20_000L);

        CompletableFuture<AuthorizationResponse> first = CompletableFuture.supplyAsync(() -> service.authorize(request));
        CompletableFuture<AuthorizationResponse> second = CompletableFuture.supplyAsync(() -> service.authorize(request));
        AuthorizationResponse a = first.get(10, TimeUnit.SECONDS);
        AuthorizationResponse b = second.get(10, TimeUnit.SECONDS);

        assertThat(a.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(b.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(b.authorizationCode()).isEqualTo(a.authorizationCode());
        assertThat(rows(request)).isEqualTo(1);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private AuthorizationRequest request(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27",
                "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private void cardServiceAnswers(CardCheckResult result) {
        cardServiceAnswers(result, cardId, accountId);
    }

    private void cardServiceAnswers(CardCheckResult result, UUID card, UUID account) {
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), result,
                card, account, "CLASSIC", "ACTIVE", MASKED_PAN, Instant.now());
    }

    private static CardVerificationResponse okAnswer(UUID card, UUID account) {
        return new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK, card, account, "CLASSIC",
                "ACTIVE", MASKED_PAN, Instant.now());
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void assertRefused(AuthorizationResponse response, RefusalCode expected) {
        assertThat(response.status()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(response.refusalCode()).isEqualTo(expected);
        assertThat(response.authorizationCode()).isNull();
        assertThat(jdbc.queryForObject("SELECT refusal_code FROM authorizations WHERE transaction_id = ?",
                String.class, response.transactionId())).isEqualTo(expected.name());
    }

    private UUID insertAccount(long balanceCents) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents) VALUES ('CHECKING', ?) RETURNING id",
                UUID.class, balanceCents);
    }

    private void insertLimits(UUID card, UUID account, long daily, long monthly) {
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, ?, ?, 0)
                """, card, account, daily, monthly);
    }

    private void insertSpend(UUID card, LocalDate day, long amountCents) {
        jdbc.update("INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (?, ?, ?)",
                card, day, amountCents);
    }

    private String storedStatus(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT status FROM authorizations WHERE transaction_id = ?",
                String.class, request.transactionId());
    }

    private Long storedAmount(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT amount_cents FROM authorizations WHERE transaction_id = ?",
                Long.class, request.transactionId());
    }

    private int rows(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT count(*) FROM authorizations WHERE transaction_id = ?",
                Integer.class, request.transactionId());
    }
}
