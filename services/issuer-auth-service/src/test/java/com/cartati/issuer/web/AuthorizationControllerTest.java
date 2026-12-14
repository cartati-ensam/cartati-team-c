package com.cartati.issuer.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.dto.CardCheckResult;
import com.cartati.issuer.dto.CardVerificationResponse;
import com.cartati.issuer.support.FakeCardService;
import com.cartati.issuer.support.TestBeans;

/**
 * The HTTP API of CFL-74 (contracts/switch-issuer.yaml), called like the switch would:
 * real JSON in, real JSON out, real PostgreSQL, fake card-service.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
@ExtendWith(OutputCaptureExtension.class)
class AuthorizationControllerTest {

    private static final String AUTHORIZATIONS = "/api/issuer/authorizations";
    private static final String PAN = "4970101234561234";
    private static final String CVV = "987";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;

    private UUID accountId;
    private UUID cardId;

    @BeforeEach
    void newCardAndAccount() {
        accountId = jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents) VALUES ('CHECKING', 100000) RETURNING id",
                UUID.class);
        cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 50000, 200000, 0)
                """, cardId, accountId);
        cardServiceAnswers(CardCheckResult.OK);
    }

    // ── POST /api/issuer/authorizations ─────────────────────────────────────

    @Test
    void an_approved_payment_answers_200_with_the_contract_fields() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        authorize(body(transactionId, 20_000))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(transactionId))
                .andExpect(jsonPath("$.status").value("AUTORISEE"))
                .andExpect(jsonPath("$.authorizationCode").isString())
                .andExpect(jsonPath("$.maskedPan").value("497010******1234"))
                .andExpect(jsonPath("$.respondedAt").isString())
                .andExpect(jsonPath("$.refusalCode").doesNotExist())
                .andExpect(jsonPath("$.pan").doesNotExist());
    }

    @Test
    void a_refused_payment_is_a_normal_200_answer() throws Exception {
        cardServiceAnswers(CardCheckResult.BLOCKED);

        authorize(body(UUID.randomUUID().toString(), 100))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUSEE"))
                .andExpect(jsonPath("$.refusalCode").value("CARTE_BLOQUEE"))
                .andExpect(jsonPath("$.authorizationCode").doesNotExist());
    }

    @Test
    void an_invalid_request_answers_400_without_deciding() throws Exception {
        String badCvv = body(UUID.randomUUID().toString(), 100).replace("\"cvv\": \"987\"", "\"cvv\": \"98\"");
        cardService.calls.set(0);

        authorize(badCvv).andExpect(status().isBadRequest());

        assertThat(cardService.calls).hasValue(0);
    }

    @Test
    void a_zero_amount_answers_400() throws Exception {
        authorize(body(UUID.randomUUID().toString(), 0)).andExpect(status().isBadRequest());
    }

    @Test
    void the_same_request_twice_answers_the_same_authorization_code() throws Exception {
        String request = body(UUID.randomUUID().toString(), 20_000);

        String first = authorize(request).andReturn().getResponse().getContentAsString();
        String second = authorize(request).andReturn().getResponse().getContentAsString();

        assertThat(code(second)).isEqualTo(code(first));
    }

    // ── GET /api/issuer/authorizations/{transactionId} ──────────────────────

    @Test
    void the_switch_can_read_the_decision_after_a_timeout() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        String decided = authorize(body(transactionId, 20_000)).andReturn().getResponse().getContentAsString();

        mvc.perform(get(AUTHORIZATIONS + "/" + transactionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTORISEE"))
                .andExpect(jsonPath("$.authorizationCode").value(code(decided)));
    }

    // ── logs ────────────────────────────────────────────────────────────────

    @Test
    void the_logs_carry_the_transaction_id_but_never_the_card_data(CapturedOutput logs) throws Exception {
        String transactionId = UUID.randomUUID().toString();

        authorize(body(transactionId, 20_000)).andExpect(status().isOk());

        assertThat(logs.getAll()).contains("txn=" + transactionId).doesNotContain(PAN, CVV);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions authorize(String json) throws Exception {
        return mvc.perform(post(AUTHORIZATIONS).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** A request exactly as written in switch-issuer.yaml. */
    private static String body(String transactionId, long amountMinor) {
        return """
                { "transactionId": "%s", "amountMinor": %d, "currency": "MAD",
                  "pan": "%s", "expiry": "12/27", "cvv": "%s", "channel": "TERMINAL",
                  "merchantId": "M-001", "merchantCountry": "MA", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(transactionId, amountMinor, PAN, CVV);
    }

    private void cardServiceAnswers(CardCheckResult result) {
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), result, cardId, accountId,
                "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
    }

    private static String code(String json) {
        int start = json.indexOf("\"authorizationCode\":\"") + "\"authorizationCode\":\"".length();
        return json.substring(start, json.indexOf('"', start));
    }
}
