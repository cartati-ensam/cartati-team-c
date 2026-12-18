package com.cartati.issuer.authorization.web;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.repository.OtpChallengeRepository;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.service.OtpCodeCleanup;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.LogCapture;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;
import com.jayway.jsonpath.JsonPath;

/**
 * CFL-84 (ISS-06): GET /api/issuer/otp/pending, called like the gateway would (X-User-Id from the JWT),
 * on a real PostgreSQL. The payments are made with AuthorizationService, as the switch would.
 * "Now" is 2027-02-14 10:00 UTC; the code is always FakeOtpCodeGenerator.CODE.
 */
@Testcontainers
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Import(TestBeans.class)
class PendingOtpTest {

    private static final String PENDING = "/api/issuer/otp/pending";
    private static final String OTP = FakeOtpCodeGenerator.CODE;
    private static final String MASKED_PAN = "497010******1234";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthorizationService payments;
    @Autowired OtpChallengeRepository challenges;
    @Autowired TransactionTemplate transaction;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;

    private UUID owner;
    private UUID cardId;
    private UUID accountId;

    /** A cardholder (owner) with an account of 1 000,00 MAD and a card with limits. */
    @BeforeEach
    void aCardholder() {
        clock.reset();
        owner = UUID.randomUUID();
        accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, owner);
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

    // ── what the owner sees ─────────────────────────────────────────────────

    @Test
    void the_owner_reads_the_code_of_the_payment_waiting_for_it() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        assertThat(payments.authorize(payment).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);

        pending(owner)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.transactionId").value(payment.transactionId().toString()))
                .andExpect(jsonPath("$.code").value(OTP))
                .andExpect(jsonPath("$.amountMinor").value(20_000))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.merchantId").value("M-001"))
                .andExpect(jsonPath("$.maskedPan").value(MASKED_PAN))
                .andExpect(jsonPath("$.expiresAt").value("2027-02-14T10:05:00Z"));
    }

    @Test
    void with_the_code_read_in_the_app_the_payment_is_approved() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        payments.authorize(payment);

        String code = JsonPath.read(
                pending(owner).andReturn().getResponse().getContentAsString(), "$.code");

        assertThat(payments.authorize(withOtp(payment, code)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    @Test
    void nothing_pending_is_204() throws Exception {
        pending(owner)
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
    }

    @Test
    void the_newest_payment_waiting_is_shown_first() throws Exception {
        payments.authorize(onlinePayment(10_000L));
        clock.advance(Duration.ofMinutes(1));
        AuthorizationRequest newest = onlinePayment(30_000L);
        payments.authorize(newest);

        pending(owner).andExpect(jsonPath("$.transactionId").value(newest.transactionId().toString()));
    }

    // ── nobody else ─────────────────────────────────────────────────────────

    @Test
    void another_user_never_sees_the_code_and_learns_nothing() throws Exception {
        payments.authorize(onlinePayment(20_000L));

        pending(UUID.randomUUID()).andExpect(status().isNoContent());
    }

    @Test
    void without_x_user_id_it_is_401() throws Exception {
        payments.authorize(onlinePayment(20_000L));

        mvc.perform(get(PENDING))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void a_x_user_id_that_is_not_a_uuid_is_refused() throws Exception {
        mvc.perform(get(PENDING).header("X-User-Id", "not-a-uuid"))
                .andExpect(status().isBadRequest());
    }

    // ── a code is shown only while it is useful ─────────────────────────────

    @Test
    void once_the_payment_is_approved_the_code_is_gone() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        payments.authorize(payment);

        payments.authorize(withOtp(payment, OTP));

        pending(owner).andExpect(status().isNoContent());
        assertThat(storedEncryptedCode(payment)).isNull();
    }

    @Test
    void after_the_last_wrong_code_the_code_is_gone() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        payments.authorize(payment);

        payments.authorize(withOtp(payment, "000001"));
        pending(owner).andExpect(status().isOk());          // still waiting: 2 attempts left
        payments.authorize(withOtp(payment, "000002"));
        payments.authorize(withOtp(payment, "000003"));

        pending(owner).andExpect(status().isNoContent());
        assertThat(storedEncryptedCode(payment)).isNull();
    }

    @Test
    void a_card_blocked_while_the_code_is_typed_wipes_the_code() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        payments.authorize(payment);
        cardServiceAnswers(CardCheckResult.BLOCKED);

        payments.authorize(withOtp(payment, OTP));

        assertThat(storedEncryptedCode(payment)).isNull();
    }

    @Test
    void an_expired_code_is_not_shown() throws Exception {
        payments.authorize(onlinePayment(20_000L));

        clock.advance(Duration.ofMinutes(5));   // valid until 10:05, exactly

        pending(owner).andExpect(status().isNoContent());
    }

    @Test
    void the_cleanup_wipes_only_the_expired_codes() {
        AuthorizationRequest old = onlinePayment(10_000L);
        payments.authorize(old);
        clock.advance(Duration.ofMinutes(4));
        AuthorizationRequest recent = onlinePayment(20_000L);
        payments.authorize(recent);
        clock.advance(Duration.ofMinutes(2));   // 10:06: the first one expired, the second one not

        new OtpCodeCleanup(challenges, transaction, clock).forgetExpiredCodes();

        assertThat(storedEncryptedCode(old)).isNull();
        assertThat(storedEncryptedCode(recent)).isNotNull();
    }

    // ── the code stays secret ───────────────────────────────────────────────

    @Test
    void the_database_never_holds_the_code_in_clear() {
        AuthorizationRequest payment = onlinePayment(20_000L);

        payments.authorize(payment);

        String row = jdbc.queryForObject("SELECT row_to_json(c)::text FROM otp_challenges c WHERE transaction_id = ?",
                String.class, payment.transactionId());
        assertThat(row).doesNotContainPattern(alone(OTP));
        assertThat(storedEncryptedCode(payment)).isNotBlank();
    }

    @Test
    void the_code_never_appears_in_the_logs_even_in_debug() throws Exception {
        AuthorizationRequest payment = onlinePayment(20_000L);
        String logs;
        try (LogCapture capture = LogCapture.startWithDebug()) {
            payments.authorize(payment);
            pending(owner).andExpect(jsonPath("$.code").value(OTP));
            payments.authorize(withOtp(payment, OTP));
            logs = capture.text();
        }

        assertThat(logs).isNotBlank().doesNotContainPattern(alone(OTP));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions pending(UUID userId) throws Exception {
        return mvc.perform(get(PENDING).header("X-User-Id", userId.toString()));
    }

    private static AuthorizationRequest onlinePayment(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27", "123",
                null, AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now());
    }

    private static AuthorizationRequest withOtp(AuthorizationRequest request, String otp) {
        return new AuthorizationRequest(request.transactionId(), request.amountMinor(), request.currency(),
                request.pan(), request.expiry(), request.cvv(), otp, request.channel(), request.merchantId(),
                request.merchantCountry(), Instant.now());
    }

    private void cardServiceAnswers(CardCheckResult result) {
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), result,
                cardId, accountId, "CLASSIC", "ACTIVE", MASKED_PAN, Instant.now());
    }

    private String storedEncryptedCode(AuthorizationRequest payment) {
        return jdbc.queryForObject("SELECT code_encrypted FROM otp_challenges WHERE transaction_id = ?",
                String.class, payment.transactionId());
    }
}
