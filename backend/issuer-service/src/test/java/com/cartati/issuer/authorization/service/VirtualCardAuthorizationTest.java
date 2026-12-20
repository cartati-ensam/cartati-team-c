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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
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
import com.cartati.issuer.authorization.dto.AuthorizationRequest.Channel;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;

/**
 * CFL-129: a virtual card that expires during an authorization, and a single-use virtual card paid twice at the
 * same moment. card-service is the fake: it answers what card-service would answer at that moment. Each test has
 * its own account (1 000,00 MAD) and its own card.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class VirtualCardAuthorizationTest {

    private static final String MASKED_PAN = "497011******5678";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService service;
    @Autowired ReversalService reversals;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;
    @Autowired JdbcTemplate jdbc;

    private UUID account;
    private UUID card;

    @BeforeEach
    void aVirtualCardOnAnAccountWith1000() {
        clock.reset();
        account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
        card = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 0)
                """, card, account);
        cardService.calls.set(0);
        cardSays(CardCheckResult.OK, Boolean.TRUE);
    }

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    // ── a virtual card expiring during the authorization ───────────────────

    @Test
    void a_card_valid_at_its_check_keeps_the_approval_even_if_it_expires_just_after() {
        AuthorizationRequest payment = terminal(20_000L);
        assertThat(service.authorize(payment).status()).isEqualTo(AuthorizationStatus.AUTORISEE);

        cardSays(CardCheckResult.VIRTUAL_EXPIRED, Boolean.TRUE);   // the expiry job closed it meanwhile
        AuthorizationResponse retry = service.authorize(payment);

        assertThat(retry.status()).as("the stored decision").isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(cardService.calls).as("a retry is not checked again").hasValue(1);
        assertThat(hold()).isEqualTo(20_000L);
    }

    @Test
    void a_new_payment_after_the_expiry_is_refused_and_reserves_nothing() {
        cardSays(CardCheckResult.VIRTUAL_EXPIRED, Boolean.FALSE);

        assertRefused(service.authorize(terminal(100L)), RefusalCode.CARTE_EXPIREE);
        assertThat(hold()).isZero();
    }

    @Test
    void a_card_that_expires_while_the_code_is_typed_is_refused() {
        cardSays(CardCheckResult.OK, Boolean.FALSE);
        AuthorizationRequest payment = online(20_000L);
        assertThat(service.authorize(payment).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);

        cardSays(CardCheckResult.VIRTUAL_EXPIRED, Boolean.FALSE);
        assertRefused(service.authorize(withCode(payment)), RefusalCode.CARTE_EXPIREE);

        assertThat(hold()).isZero();
    }

    // ── a single-use virtual card ───────────────────────────────────────────

    /** card-service has not read the event of the first approval yet: it still says OK. */
    @Test
    void a_single_use_card_pays_once_even_if_card_service_does_not_know_it_yet() {
        assertThat(service.authorize(terminal(20_000L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);

        AuthorizationResponse second = service.authorize(terminal(100L));

        assertRefused(second, RefusalCode.CARTE_EXPIREE);
        assertThat(hold()).isEqualTo(20_000L);
        assertThat(jdbc.queryForObject("""
                SELECT payload->>'refusalCode' FROM outbox_events WHERE payload->>'operationId' = ?
                """, String.class, second.transactionId().toString()))
                .as("the cardholder sees why").isEqualTo("CARTE_EXPIREE");
    }

    @Test
    void the_same_payment_sent_again_keeps_its_approval() {
        AuthorizationRequest payment = terminal(20_000L);
        service.authorize(payment);

        assertThat(service.authorize(payment).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(hold()).isEqualTo(20_000L);
    }

    @Test
    void a_refused_payment_does_not_use_the_card() {
        assertRefused(service.authorize(terminal(100_001L)), RefusalCode.SOLDE_INSUFFISANT);

        assertThat(service.authorize(terminal(100L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void a_payment_waiting_for_its_code_does_not_use_the_card_and_never_blocks_itself() {
        AuthorizationRequest online = online(20_000L);
        service.authorize(online);

        assertThat(service.authorize(withCode(online)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void the_card_stays_used_after_its_payment_is_reversed() {   // decided with the user: like card-service
        AuthorizationRequest payment = terminal(20_000L);
        service.authorize(payment);
        reversals.reverse(payment.transactionId());

        assertRefused(service.authorize(terminal(100L)), RefusalCode.CARTE_EXPIREE);
        assertThat(hold()).isZero();
    }

    @Test
    void a_virtual_card_for_several_payments_and_a_classic_card_pay_again() {
        cardSays(CardCheckResult.OK, Boolean.FALSE);
        assertThat(service.authorize(terminal(100L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(service.authorize(terminal(100L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);

        cardSays(CardCheckResult.OK, null);   // CLASSIC: no singleUse in the answer
        assertThat(service.authorize(terminal(100L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(hold()).isEqualTo(300L);
    }

    @Test
    void another_single_use_card_of_the_same_account_still_pays() {
        service.authorize(terminal(100L));
        UUID otherCard = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 0)
                """, otherCard, account);
        UUID itsAccount = account;
        cardService.behaviour = call -> answer(call.transactionId(), CardCheckResult.OK, otherCard, itsAccount,
                Boolean.TRUE);

        assertThat(service.authorize(terminal(100L)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    // ── at the same moment ──────────────────────────────────────────────────

    /** Both pass the card check before any of them is decided: the account lock puts them in a row. */
    @RepeatedTest(3)
    void two_payments_at_the_same_moment_with_a_single_use_card_one_is_approved() throws Exception {
        CountDownLatch bothChecked = new CountDownLatch(2);
        UUID itsCard = card;
        UUID itsAccount = account;
        cardService.behaviour = call -> {
            bothChecked.countDown();
            await(bothChecked);
            return answer(call.transactionId(), CardCheckResult.OK, itsCard, itsAccount, Boolean.TRUE);
        };

        List<AuthorizationResponse> answers = allAtOnce(List.of(
                () -> service.authorize(terminal(20_000L)),
                () -> service.authorize(terminal(30_000L))));

        assertOneApprovedOneExpired(answers);
    }

    @RepeatedTest(3)
    void two_online_payments_with_their_codes_at_the_same_moment_one_is_approved() throws Exception {
        AuthorizationRequest first = online(20_000L);
        AuthorizationRequest second = online(30_000L);
        service.authorize(first);
        service.authorize(second);

        List<AuthorizationResponse> answers = allAtOnce(List.of(
                () -> service.authorize(withCode(first)),
                () -> service.authorize(withCode(second))));

        assertOneApprovedOneExpired(answers);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void assertOneApprovedOneExpired(List<AuthorizationResponse> answers) {
        assertThat(answers).extracting(AuthorizationResponse::status)
                .containsExactlyInAnyOrder(AuthorizationStatus.AUTORISEE, AuthorizationStatus.REFUSEE);
        AuthorizationResponse approved = answers.stream()
                .filter(a -> a.status() == AuthorizationStatus.AUTORISEE).findFirst().orElseThrow();
        AuthorizationResponse refused = answers.stream()
                .filter(a -> a.status() == AuthorizationStatus.REFUSEE).findFirst().orElseThrow();
        assertThat(refused.refusalCode()).isEqualTo(RefusalCode.CARTE_EXPIREE);
        assertThat(hold()).as("only the approved one is reserved").isEqualTo(jdbc.queryForObject(
                "SELECT amount_cents FROM authorizations WHERE transaction_id = ?", Long.class,
                approved.transactionId()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?", Integer.class,
                refused.transactionId())).isZero();
    }

    private void assertRefused(AuthorizationResponse answer, RefusalCode expected) {
        assertThat(answer.status()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(answer.refusalCode()).isEqualTo(expected);
        assertThat(jdbc.queryForObject("SELECT refusal_code FROM authorizations WHERE transaction_id = ?",
                String.class, answer.transactionId())).isEqualTo(expected.name());
    }

    private void cardSays(CardCheckResult result, Boolean singleUse) {
        UUID itsCard = card;
        UUID itsAccount = account;
        cardService.behaviour = call -> answer(call.transactionId(), result, itsCard, itsAccount, singleUse);
    }

    private static CardVerificationResponse answer(UUID transactionId, CardCheckResult result, UUID card,
                                                   UUID account, Boolean singleUse) {
        String productType = singleUse == null ? "CLASSIC" : "VIRTUAL";
        return new CardVerificationResponse(transactionId, result, card, account, productType, "ACTIVE", MASKED_PAN,
                Instant.now(), singleUse);
    }

    private static AuthorizationRequest terminal(long amountMinor) {
        return request(amountMinor, Channel.TERMINAL);
    }

    private static AuthorizationRequest online(long amountMinor) {
        return request(amountMinor, Channel.ECOMMERCE);
    }

    private static AuthorizationRequest request(long amountMinor, Channel channel) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970111234565678", "12/27", "123",
                null, channel, "M-001", "MA", Instant.now());
    }

    private static AuthorizationRequest withCode(AuthorizationRequest request) {
        return new AuthorizationRequest(request.transactionId(), request.amountMinor(), request.currency(),
                request.pan(), request.expiry(), request.cvv(), FakeOtpCodeGenerator.CODE, request.channel(),
                request.merchantId(), request.merchantCountry(), Instant.now());
    }

    private long hold() {
        return jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, account);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("both payments reached card-service").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static List<AuthorizationResponse> allAtOnce(List<Callable<AuthorizationResponse>> calls)
            throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<AuthorizationResponse>> running = new ArrayList<>();
            for (Callable<AuthorizationResponse> call : calls) {
                running.add(threads.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            List<AuthorizationResponse> answers = new ArrayList<>();
            for (Future<AuthorizationResponse> one : running) {
                answers.add(one.get(30, TimeUnit.SECONDS));
            }
            return answers;
        } finally {
            threads.shutdownNow();
        }
    }
}
