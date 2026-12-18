package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.AuthorizationConflictException;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;

/**
 * The decision of CFL-74 and the OTP of CFL-81 on a real PostgreSQL, with card-service replaced
 * by a hand-written fake (no Mockito: it does not run on the Java 25 used on some machines).
 * "Today" starts at 2027-02-14 10:00 (UTC) in every test; the OTP is always the known FakeOtpCodeGenerator.CODE.
 * Each test creates its own account and card.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class AuthorizationServiceTest {

    private static final LocalDate TODAY = TestBeans.TODAY;
    private static final String MASKED_PAN = "497010******1234";
    private static final String OTP = FakeOtpCodeGenerator.CODE;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;

    private UUID accountId;
    private UUID cardId;

    /** A classic card with 1 000,00 MAD, daily limit 500,00 MAD, monthly limit 2 000,00 MAD. */
    @BeforeEach
    void newCardAndAccount() {
        clock.reset();
        accountId = insertAccount(100_000L);
        cardId = UUID.randomUUID();
        insertLimits(cardId, accountId, 50_000L, 200_000L);
        cardService.calls.set(0);
        cardServiceAnswers(CardCheckResult.OK);
    }

    /** The clock is shared with the other test classes (same Spring context): leave it as found. */
    @AfterEach
    void putTheClockBack() {
        clock.reset();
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

        assertThat(response.status()).isEqualTo(AuthorizationStatus.REFUSEE);   // as the contract asks (CFL-88)
        assertThat(response.refusalCode()).isEqualTo(RefusalCode.BANQUE_INDISPONIBLE);
        assertThat(cardService.calls).hasValue(0);
        assertThat(storedStatus(request)).isEqualTo("ANNULEE");     // the reversal is not forgotten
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

    // ── OTP of online payments (CFL-81) ─────────────────────────────────────

    @Test
    void an_online_payment_asks_for_an_otp_and_keeps_only_its_hash() {
        AuthorizationRequest request = ecommerce(20_000L);

        AuthorizationResponse response = service.authorize(request);

        assertThat(response.status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(response.refusalCode()).isNull();
        assertThat(response.authorizationCode()).isNull();
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        assertThat(storedStatus(request)).isEqualTo("OTP_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT otp_required FROM authorizations WHERE transaction_id = ?",
                Boolean.class, request.transactionId())).isTrue();

        String hash = jdbc.queryForObject("SELECT code_hash FROM otp_challenges WHERE transaction_id = ?",
                String.class, request.transactionId());
        assertThat(hash).matches("^[0-9a-f]{64}$").doesNotContain(OTP);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM otp_challenges WHERE transaction_id = ?",
                OffsetDateTime.class, request.transactionId()).toInstant())
                .isEqualTo(clock.instant().plus(Duration.ofMinutes(5)));
        assertThat(attempts(request)).isZero();
    }

    @Test
    void nothing_is_checked_on_the_account_before_the_otp() {
        UUID poorAccount = insertAccount(1L);
        UUID poorCard = UUID.randomUUID();
        insertLimits(poorCard, poorAccount, 50_000L, 200_000L);
        cardServiceAnswers(CardCheckResult.OK, poorCard, poorAccount);

        // balance too low, but the code is asked first: the refusal comes after the right code
        assertThat(service.authorize(ecommerce(20_000L)).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
    }

    @Test
    void a_blocked_card_is_refused_at_once_without_otp() {
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest request = ecommerce(100L);

        assertRefused(service.authorize(request), RefusalCode.CARTE_BLOQUEE);
        assertThat(challenges(request)).isZero();
    }

    @Test
    void a_payment_at_a_terminal_needs_no_otp() {
        AuthorizationRequest request = request(20_000L);

        assertThat(service.authorize(request).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(challenges(request)).isZero();
    }

    @Test
    void the_same_online_request_without_otp_gets_otp_required_again() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        AuthorizationResponse again = service.authorize(request);

        assertThat(again.status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(cardService.calls).hasValue(1);
        assertThat(challenges(request)).isEqualTo(1);   // no second code
    }

    @Test
    void the_right_code_approves_the_payment() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        AuthorizationResponse response = service.authorize(withOtp(request, OTP));

        assertThat(response.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(response.refusalCode()).isNull();
        assertThat(response.authorizationCode()).matches("^[A-Z0-9]{6}$");
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        assertThat(storedStatus(request)).isEqualTo("AUTORISEE");
        assertThat(jdbc.queryForObject("SELECT account_id FROM authorizations WHERE transaction_id = ?",
                UUID.class, request.transactionId())).isEqualTo(accountId);
        assertThat(cardService.calls).hasValue(2);   // the card is checked again with the code
    }

    @Test
    void the_right_code_still_respects_the_balance() {
        UUID poorAccount = insertAccount(5_000L);
        UUID poorCard = UUID.randomUUID();
        insertLimits(poorCard, poorAccount, 50_000L, 200_000L);
        cardServiceAnswers(CardCheckResult.OK, poorCard, poorAccount);
        AuthorizationRequest request = ecommerce(5_001L);
        service.authorize(request);

        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.SOLDE_INSUFFISANT);
    }

    @Test
    void the_right_code_still_respects_the_limits() {
        insertSpend(cardId, TODAY, 40_000L);          // 400 already spent today, limit 500
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.PLAFOND_DEPASSE);
    }

    @Test
    void a_wrong_code_uses_one_attempt_and_asks_again() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        AuthorizationResponse response = service.authorize(withOtp(request, "000000"));

        assertThat(response.status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(response.refusalCode()).isNull();
        assertThat(attempts(request)).isEqualTo(1);
    }

    @Test
    void a_wrong_code_then_the_right_one_approves() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        service.authorize(withOtp(request, "000000"));

        assertThat(service.authorize(withOtp(request, OTP)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void three_wrong_codes_refuse_the_payment_and_the_right_code_comes_too_late() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        assertThat(service.authorize(withOtp(request, "000001")).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(service.authorize(withOtp(request, "000002")).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertRefused(service.authorize(withOtp(request, "000003")), RefusalCode.OTP_INVALIDE);
        assertThat(attempts(request)).isEqualTo(3);

        // the payment is over: the right code changes nothing
        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.OTP_INVALIDE);
        assertThat(attempts(request)).isEqualTo(3);
    }

    @Test
    void the_right_code_typed_too_late_is_refused() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        clock.advance(Duration.ofMinutes(6));

        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.OTP_INVALIDE);
    }

    @Test
    void the_right_code_typed_just_in_time_is_accepted() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        clock.advance(Duration.ofMinutes(5).minusSeconds(1));

        assertThat(service.authorize(withOtp(request, OTP)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void a_card_blocked_while_the_otp_is_typed_is_refused() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        cardServiceAnswers(CardCheckResult.BLOCKED);   // the holder blocks the card meanwhile

        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.CARTE_BLOQUEE);
    }

    @Test
    void card_service_down_when_the_otp_comes_means_refused() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        cardService.behaviour = call -> {
            throw new CardServiceUnavailableException("timeout");
        };

        assertRefused(service.authorize(withOtp(request, OTP)), RefusalCode.BANQUE_INDISPONIBLE);
    }

    @Test
    void the_otp_with_another_amount_is_a_conflict_and_changes_nothing() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        AuthorizationRequest otherAmount = new AuthorizationRequest(request.transactionId(), 99_999L, "MAD",
                request.pan(), request.expiry(), request.cvv(), OTP, request.channel(), request.merchantId(),
                null, Instant.now());

        assertThatThrownBy(() -> service.authorize(otherAmount)).isInstanceOf(AuthorizationConflictException.class);
        assertThat(storedStatus(request)).isEqualTo("OTP_REQUIRED");
        assertThat(attempts(request)).isZero();
    }

    @Test
    void the_otp_sent_with_another_card_is_a_conflict_and_changes_nothing() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        cardServiceAnswers(CardCheckResult.OK, UUID.randomUUID(), accountId);   // another card answered

        assertThatThrownBy(() -> service.authorize(withOtp(request, OTP)))
                .isInstanceOf(AuthorizationConflictException.class);
        assertThat(storedStatus(request)).isEqualTo("OTP_REQUIRED");
    }

    @Test
    void the_otp_sent_again_after_the_approval_gets_the_same_answer() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        AuthorizationResponse approved = service.authorize(withOtp(request, OTP));

        AuthorizationResponse again = service.authorize(withOtp(request, OTP));

        assertThat(again.status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(again.authorizationCode()).isEqualTo(approved.authorizationCode());
        assertThat(cardService.calls).hasValue(2);   // decided once: no third card check
    }

    @Test
    void two_wrong_codes_at_the_same_time_count_as_two_attempts() throws Exception {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        // card-service is slow, so both codes are checked at the same moment
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer(cardId, accountId);
        };

        CompletableFuture<AuthorizationResponse> first =
                CompletableFuture.supplyAsync(() -> service.authorize(withOtp(request, "000001")));
        CompletableFuture<AuthorizationResponse> second =
                CompletableFuture.supplyAsync(() -> service.authorize(withOtp(request, "000002")));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);

        assertThat(attempts(request)).isEqualTo(2);   // the lock on the authorization: no lost attempt
        assertThat(storedStatus(request)).isEqualTo("OTP_REQUIRED");
    }

    // ── reservation of the money (CFL-75) ───────────────────────────────────

    @Test
    void an_approved_payment_reserves_its_amount_and_leaves_the_balance() {
        service.authorize(request(20_000L));

        assertThat(balance(accountId)).isEqualTo(100_000L);     // the balance moves at the capture
        assertThat(hold(accountId)).isEqualTo(20_000L);
    }

    @Test
    void an_approved_payment_writes_one_debit_line_in_the_ledger() {
        AuthorizationRequest request = request(20_000L);

        service.authorize(request);

        assertThat(jdbc.queryForMap("""
                SELECT account_id, transaction_id, operation_id, entry_type, amount_cents
                FROM ledger_entries WHERE transaction_id = ?
                """, request.transactionId()))
                .containsEntry("account_id", accountId)
                .containsEntry("transaction_id", request.transactionId())
                .containsEntry("operation_id", request.transactionId())
                .containsEntry("entry_type", "DEBIT")
                .containsEntry("amount_cents", 20_000L);
    }

    @Test
    void an_approved_payment_counts_in_the_spending_of_the_day() {
        service.authorize(request(20_000L));
        service.authorize(request(5_000L));

        assertThat(spent(cardId, TODAY)).isEqualTo(25_000L);
    }

    @Test
    void money_already_reserved_cannot_be_spent_again() {
        UUID account = insertAccount(30_000L);
        UUID card = UUID.randomUUID();
        insertLimits(card, account, 500_000L, 900_000L);
        cardServiceAnswers(CardCheckResult.OK, card, account);

        assertThat(service.authorize(request(20_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        // balance 300, 200 reserved: only 100 left
        assertRefused(service.authorize(request(20_000L)), RefusalCode.SOLDE_INSUFFISANT);
        assertThat(hold(account)).isEqualTo(20_000L);
    }

    @Test
    void a_refused_payment_reserves_nothing() {
        UUID poorAccount = insertAccount(5_000L);
        UUID poorCard = UUID.randomUUID();
        insertLimits(poorCard, poorAccount, 50_000L, 200_000L);
        cardServiceAnswers(CardCheckResult.OK, poorCard, poorAccount);
        AuthorizationRequest request = request(5_001L);

        service.authorize(request);

        assertThat(hold(poorAccount)).isZero();
        assertThat(ledgerLines(request)).isZero();
        assertThat(spent(poorCard, TODAY)).isZero();
    }

    @Test
    void the_same_request_twice_reserves_once() {
        AuthorizationRequest request = request(20_000L);

        service.authorize(request);
        service.authorize(request);

        assertThat(hold(accountId)).isEqualTo(20_000L);
        assertThat(ledgerLines(request)).isEqualTo(1);
        assertThat(spent(cardId, TODAY)).isEqualTo(20_000L);
    }

    @Test
    void two_identical_requests_at_the_same_time_reserve_once() throws Exception {
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer(cardId, accountId);
        };
        AuthorizationRequest request = request(20_000L);

        CompletableFuture<AuthorizationResponse> first = CompletableFuture.supplyAsync(() -> service.authorize(request));
        CompletableFuture<AuthorizationResponse> second = CompletableFuture.supplyAsync(() -> service.authorize(request));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);

        assertThat(hold(accountId)).isEqualTo(20_000L);
        assertThat(ledgerLines(request)).isEqualTo(1);
        assertThat(spent(cardId, TODAY)).isEqualTo(20_000L);
    }

    @Test
    void two_payments_at_the_same_time_never_spend_the_same_money() throws Exception {
        UUID account = insertAccount(30_000L);
        UUID card = UUID.randomUUID();
        insertLimits(card, account, 500_000L, 900_000L);
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer(card, account);
        };

        // 300 on the account, two payments of 200 at the same moment: only one can pass
        CompletableFuture<AuthorizationResponse> first =
                CompletableFuture.supplyAsync(() -> service.authorize(request(20_000L)));
        CompletableFuture<AuthorizationResponse> second =
                CompletableFuture.supplyAsync(() -> service.authorize(request(20_000L)));
        AuthorizationResponse a = first.get(10, TimeUnit.SECONDS);
        AuthorizationResponse b = second.get(10, TimeUnit.SECONDS);

        assertThat(List.of(a.status(), b.status()))
                .containsExactlyInAnyOrder(AuthorizationStatus.AUTORISEE, AuthorizationStatus.REFUSEE);
        assertThat(hold(account)).isEqualTo(20_000L);
    }

    @Test
    void an_online_payment_reserves_nothing_before_the_right_code() {
        AuthorizationRequest request = ecommerce(20_000L);

        service.authorize(request);
        assertThat(hold(accountId)).isZero();

        service.authorize(withOtp(request, OTP));
        assertThat(hold(accountId)).isEqualTo(20_000L);
        assertThat(ledgerLines(request)).isEqualTo(1);
    }

    @Test
    void a_payment_in_another_currency_than_the_account_is_refused() {
        AuthorizationRequest euros = new AuthorizationRequest(UUID.randomUUID(), 1_000L, "EUR", "4970101234561234",
                "12/27", "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "FR", Instant.now());

        assertRefused(service.authorize(euros), RefusalCode.SOLDE_INSUFFISANT);
        assertThat(hold(accountId)).isZero();
    }

    @Test
    void a_card_refusal_naming_an_account_this_bank_does_not_have_is_recorded() {
        // before CFL-75 this broke the foreign key of authorizations.account_id: 500 instead of a refusal
        cardServiceAnswers(CardCheckResult.BLOCKED, cardId, UUID.randomUUID());
        AuthorizationRequest request = request(100L);

        assertRefused(service.authorize(request), RefusalCode.CARTE_BLOQUEE);
        assertThat(jdbc.queryForObject("SELECT account_id FROM authorizations WHERE transaction_id = ?",
                UUID.class, request.transactionId())).isNull();
    }

    @Test
    void a_card_refusal_keeps_a_known_account() {
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest request = request(100L);

        service.authorize(request);

        assertThat(jdbc.queryForObject("SELECT account_id FROM authorizations WHERE transaction_id = ?",
                UUID.class, request.transactionId())).isEqualTo(accountId);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private AuthorizationRequest request(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27",
                "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private AuthorizationRequest ecommerce(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27",
                "123", null, AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now());
    }

    /** The same request sent again by the acquirer, this time with the code typed by the customer. */
    private static AuthorizationRequest withOtp(AuthorizationRequest request, String otp) {
        return new AuthorizationRequest(request.transactionId(), request.amountMinor(), request.currency(),
                request.pan(), request.expiry(), request.cvv(), otp, request.channel(), request.merchantId(),
                request.merchantCountry(), Instant.now());
    }

    private int attempts(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT attempts FROM otp_challenges WHERE transaction_id = ?",
                Integer.class, request.transactionId());
    }

    private int challenges(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT count(*) FROM otp_challenges WHERE transaction_id = ?",
                Integer.class, request.transactionId());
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
                "INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id) VALUES ('CHECKING', ?, gen_random_uuid(), gen_random_uuid()) RETURNING id",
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

    private long balance(UUID account) {
        return jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, account);
    }

    private long hold(UUID account) {
        return jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, account);
    }

    private long spent(UUID card, LocalDate day) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM daily_spend WHERE card_id = ? AND spend_date = ?",
                Long.class, card, day);
    }

    private int ledgerLines(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?",
                Integer.class, request.transactionId());
    }

    private int rows(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT count(*) FROM authorizations WHERE transaction_id = ?",
                Integer.class, request.transactionId());
    }
}
