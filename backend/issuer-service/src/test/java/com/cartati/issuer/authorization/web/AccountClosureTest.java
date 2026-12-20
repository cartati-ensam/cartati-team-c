package com.cartati.issuer.authorization.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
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
import com.cartati.issuer.authorization.dto.CloseAccountRequest;
import com.cartati.issuer.authorization.dto.CloseAccountResponse;
import com.cartati.issuer.authorization.service.AccountClosureService;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.LogCapture;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;

/**
 * CFL-123: POST /internal/v1/accounts/{accountId}/close, called like card-service would. Real JSON, real
 * PostgreSQL. By default: a prepaid card with 300,00 MAD, and a current account of the same holder with 1 000,00.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class AccountClosureTest {

    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;
    private static final String PAN = "4970101234561234";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountClosureService service;
    @Autowired AuthorizationService payments;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;

    private final UUID owner = UUID.randomUUID();
    private UUID prepaid;
    private UUID current;
    private UUID card;

    @BeforeEach
    void aPrepaidCardAndACurrentAccount() {
        clock.reset();
        prepaid = account("PREPAID", 30_000L, 0L, "ACTIVE", owner);
        current = account("CHECKING", 100_000L, 0L, "ACTIVE", owner);
        card = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 1000000, 1000000, 500000, 0)
                """, card, prepaid);
        UUID itsCard = card;
        UUID itsAccount = prepaid;
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), CardCheckResult.OK, itsCard,
                itsAccount, "PREPAID", "ACTIVE", "497010******1234", Instant.now());
    }

    // ── the closing ─────────────────────────────────────────────────────────

    @Test
    void the_balance_goes_to_the_current_account_and_the_card_account_is_closed() throws Exception {
        close(prepaid, current)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$.accountId").value(prepaid.toString()))
                .andExpect(jsonPath("$.paidOutMinor").value(30_000))
                .andExpect(jsonPath("$.payout").value("TRANSFER"))
                .andExpect(jsonPath("$.targetAccountId").value(current.toString()))
                .andExpect(jsonPath("$.closedAt").value("2027-02-14T10:00:00Z"));

        assertAccount(prepaid, 0L, "CLOSED");
        assertAccount(current, 130_000L, "ACTIVE");
        List<Map<String, Object>> lines = ledger(prepaid);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).containsEntry("entry_type", "CLOSURE_CREDIT").containsEntry("account_id", current)
                .containsEntry("amount_cents", 30_000L).containsEntry("transaction_id", null);
        assertThat(lines.get(1)).containsEntry("entry_type", "CLOSURE_PAYOUT").containsEntry("account_id", prepaid)
                .containsEntry("amount_cents", 30_000L).containsEntry("transaction_id", null);
    }

    @Test
    void without_a_current_account_the_balance_is_paid_in_cash() throws Exception {
        close(prepaid, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$.paidOutMinor").value(30_000))
                .andExpect(jsonPath("$.payout").value("CASH"));

        assertAccount(prepaid, 0L, "CLOSED");
        assertAccount(current, 100_000L, "ACTIVE");
        assertThat(ledger(prepaid)).extracting(line -> line.get("entry_type")).containsExactly("CLOSURE_PAYOUT");
        assertThat(jdbc.queryForMap("SELECT * FROM account_closures WHERE account_id = ?", prepaid))
                .containsEntry("card_id", card).containsEntry("payout", "CASH")
                .containsEntry("paid_out_cents", 30_000L).containsEntry("target_account_id", null);
    }

    @Test
    void an_empty_card_is_closed_without_ledger_line() throws Exception {
        UUID empty = account("PREPAID", 0L, 0L, "ACTIVE", owner);

        close(empty, current).andExpect(status().isOk()).andExpect(jsonPath("$.paidOutMinor").value(0));

        assertAccount(empty, 0L, "CLOSED");
        assertAccount(current, 100_000L, "ACTIVE");
        assertThat(ledger(empty)).isEmpty();
    }

    @Test
    void the_same_call_again_gives_the_same_answer_and_pays_once() throws Exception {
        String first = close(prepaid, current).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        clock.advance(java.time.Duration.ofMinutes(5));

        String again = close(prepaid, current).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        String asCash = close(prepaid, null).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(again).isEqualTo(first);
        assertThat(asCash).as("the first answer, whatever is asked now").isEqualTo(first);
        assertAccount(current, 130_000L, "ACTIVE");
        assertThat(ledger(prepaid)).hasSize(2);
    }

    @RepeatedTest(3)
    void five_calls_at_the_same_moment_pay_once() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<CloseAccountResponse>> calls = java.util.stream.IntStream.range(0, 5)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                    await(go);
                    return service.close(prepaid, new CloseAccountRequest(card, current));
                })).toList();
        go.countDown();

        for (CompletableFuture<CloseAccountResponse> call : calls) {
            assertThat(call.get(30, TimeUnit.SECONDS).paidOutMinor()).isEqualTo(30_000L);
        }
        assertAccount(prepaid, 0L, "CLOSED");
        assertAccount(current, 130_000L, "ACTIVE");
        assertThat(ledger(prepaid)).hasSize(2);
    }

    // ── refused: nothing moves ──────────────────────────────────────────────

    @Test
    void a_payment_not_captured_yet_refuses_the_closing() throws Exception {
        assertThat(pay(10_000L).status()).isEqualTo(AuthorizationStatus.AUTORISEE);

        refused(close(prepaid, current), 409, "HOLD_PENDING");

        assertAccount(prepaid, 30_000L, "ACTIVE");
        assertAccount(current, 100_000L, "ACTIVE");
        assertThat(ledger(prepaid)).isEmpty();
    }

    @Test
    void a_current_account_is_not_closed_this_way() throws Exception {
        UUID other = account("CHECKING", 100_000L, 0L, "ACTIVE", owner);

        refused(close(current, other), 422, "ACCOUNT_NOT_PREPAID");
        refused(close(current, null), 422, "ACCOUNT_NOT_PREPAID");

        assertAccount(current, 100_000L, "ACTIVE");
    }

    @Test
    void the_money_never_goes_to_another_holder() throws Exception {
        UUID stranger = account("CHECKING", 0L, 0L, "ACTIVE", UUID.randomUUID());

        refused(close(prepaid, stranger), 422, "TARGET_NOT_SAME_OWNER");

        assertAccount(prepaid, 30_000L, "ACTIVE");
        assertAccount(stranger, 0L, "ACTIVE");
    }

    @Test
    void the_receiving_account_must_be_another_open_current_account_in_the_same_currency() throws Exception {
        UUID otherPrepaid = account("PREPAID", 0L, 0L, "ACTIVE", owner);
        UUID closedOne = account("CHECKING", 0L, 0L, "CLOSED", owner);
        UUID inEuros = account(UUID.randomUUID(), "CHECKING", 0L, 0L, "ACTIVE", owner, "EUR");

        for (UUID target : List.of(prepaid, otherPrepaid, closedOne, inEuros)) {
            refused(close(prepaid, target), 422, "TARGET_NOT_ALLOWED");
        }

        assertAccount(prepaid, 30_000L, "ACTIVE");
        assertThat(ledger(prepaid)).isEmpty();
    }

    @Test
    void an_unknown_account_is_404() throws Exception {
        refused(close(UUID.randomUUID(), null), 404, "NOT_FOUND");
        refused(close(prepaid, UUID.randomUUID()), 404, "NOT_FOUND");

        assertAccount(prepaid, 30_000L, "ACTIVE");
    }

    @Test
    void a_request_without_card_is_invalid() throws Exception {
        refused(mvc.perform(post("/internal/v1/accounts/{id}/close", prepaid)
                .contentType(MediaType.APPLICATION_JSON).content("{}")), 400, "VALIDATION_ERROR");
        refused(mvc.perform(post("/internal/v1/accounts/{id}/close", "not-a-uuid")
                .contentType(MediaType.APPLICATION_JSON).content(body(null))), 400, "VALIDATION_ERROR");
    }

    // ── after the closing ───────────────────────────────────────────────────

    /** card-service closes the card only after this answer: until then its check still says OK. */
    @Test
    void a_payment_after_the_closing_is_refused_even_if_the_card_is_not_closed_yet() throws Exception {
        close(prepaid, current).andExpect(status().isOk());

        AuthorizationResponse answer = pay(100L);

        assertThat(answer.status()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(answer.refusalCode()).isEqualTo(RefusalCode.CARTE_BLOQUEE);
        assertAccount(prepaid, 0L, "CLOSED");
        assertThat(jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, prepaid)).isZero();
    }

    @Test
    void an_online_payment_whose_code_comes_after_the_closing_is_refused() throws Exception {
        AuthorizationRequest online = request(100L, Channel.ECOMMERCE, null);
        assertThat(payments.authorize(online).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        close(prepaid, current).andExpect(status().isOk());

        AuthorizationResponse answer = payments.authorize(request(100L, Channel.ECOMMERCE, online));

        assertThat(answer.refusalCode()).isEqualTo(RefusalCode.CARTE_BLOQUEE);
    }

    @Test
    void the_logs_name_the_accounts_never_the_card_number() throws Exception {
        try (LogCapture logs = LogCapture.startWithDebug()) {
            close(prepaid, current).andExpect(status().isOk());
            pay(100L);

            assertThat(logs.text()).contains("Compte prépayé fermé", prepaid.toString())
                    .doesNotContain(PAN);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions close(UUID account, UUID target) throws Exception {
        return mvc.perform(post("/internal/v1/accounts/{accountId}/close", account)
                .contentType(MediaType.APPLICATION_JSON).content(body(target)));
    }

    private String body(UUID target) {
        return target == null
                ? "{\"cardId\":\"" + card + "\"}"
                : "{\"cardId\":\"" + card + "\",\"targetAccountId\":\"" + target + "\"}";
    }

    private static void refused(ResultActions result, int httpStatus, String code) throws Exception {
        result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value(code));
    }

    private AuthorizationResponse pay(long amountMinor) {
        return payments.authorize(request(amountMinor, Channel.TERMINAL, null));
    }

    /** @param waiting the online payment to finish with its code, or null for a new payment */
    private static AuthorizationRequest request(long amountMinor, Channel channel, AuthorizationRequest waiting) {
        UUID id = waiting == null ? UUID.randomUUID() : waiting.transactionId();
        String otp = waiting == null ? null : FakeOtpCodeGenerator.CODE;
        return new AuthorizationRequest(id, amountMinor, "MAD", PAN, "12/27", "123", otp, channel, "M-001", "MA",
                Instant.now());
    }

    private UUID account(String type, long balanceCents, long holdCents, String status, UUID user) {
        return account(UUID.randomUUID(), type, balanceCents, holdCents, status, user, "MAD");
    }

    private UUID account(UUID id, String type, long balanceCents, long holdCents, String status, UUID user,
                         String currency) {
        jdbc.update("""
                INSERT INTO accounts (id, account_type, balance_cents, hold_cents, status, owner_user_id, agent_id,
                                      currency)
                VALUES (?, ?, ?, ?, ?, ?, gen_random_uuid(), ?)
                """, id, type, balanceCents, holdCents, status, user, currency);
        return id;
    }

    private void assertAccount(UUID account, long balanceCents, String status) {
        assertThat(jdbc.queryForMap("SELECT balance_cents, status FROM accounts WHERE id = ?", account))
                .containsEntry("balance_cents", balanceCents)
                .containsEntry("status", status);
    }

    /** The ledger lines of a closing, in alphabetical order of their type. */
    private List<Map<String, Object>> ledger(UUID closedAccount) {
        return jdbc.queryForList("""
                SELECT account_id, transaction_id, entry_type, amount_cents FROM ledger_entries
                WHERE operation_id = ? ORDER BY entry_type
                """, closedAccount);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
