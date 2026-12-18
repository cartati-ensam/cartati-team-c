package com.cartati.issuer.authorization.web;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.LogCapture;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * The HTTP API of CFL-74 and CFL-81 (contracts/switch-issuer.yaml), called like the switch would:
 * real JSON in, real JSON out, real PostgreSQL, fake card-service.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class AuthorizationControllerTest {

    private static final String AUTHORIZATIONS = "/api/issuer/authorizations";
    private static final String PAN = "4970101234561234";
    private static final String CVV = "987";
    private static final String OTP = FakeOtpCodeGenerator.CODE;
    private static final String WRONG_OTP = "731904";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;

    private UUID accountId;
    private UUID cardId;
    /** The service's log events, read from Logback directly: does not depend on the console nor on test order. */
    private LogCapture logs;

    @BeforeEach
    void captureLogs() {
        logs = LogCapture.start();
    }

    @AfterEach
    void stopCapturingLogs() {
        logs.close();
    }

    @BeforeEach
    void newCardAndAccount() {
        accountId = jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id) VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id",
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

    // ── errors (problem+json, contracts/common/common.yaml) ─────────────────

    @Test
    void the_same_transaction_id_with_another_amount_answers_409() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        authorize(body(transactionId, 20_000)).andExpect(status().isOk());

        authorize(body(transactionId, 99_999))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://cartati/errors/idempotency-conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
                .andExpect(jsonPath("$.title").isString())
                .andExpect(jsonPath("$.transactionId").value(transactionId));
    }

    @Test
    void an_unknown_transaction_answers_404() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        mvc.perform(get(AUTHORIZATIONS + "/" + transactionId))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://cartati/errors/not-found"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.transactionId").value(transactionId));
    }

    @Test
    void an_invalid_field_answers_400_with_the_field_names_but_never_their_values() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        String badRequest = body(transactionId, 100)
                .replace("\"cvv\": \"987\"", "\"cvv\": \"98\"")
                .replace("\"currency\": \"MAD\"", "\"currency\": \"mad\"");

        String answer = authorize(badRequest)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.type").value("https://cartati/errors/validation-error"))
                .andExpect(jsonPath("$.errors.cvv").exists())
                .andExpect(jsonPath("$.errors.currency").exists())
                .andExpect(jsonPath("$.transactionId").value(transactionId))
                .andReturn().getResponse().getContentAsString();

        assertThat(answer).doesNotContain(PAN, "\"98\"");
    }

    @Test
    void an_unreadable_body_answers_400_without_quoting_it() throws Exception {
        String broken = "{ \"pan\": \"" + PAN + "\", \"amountMinor\": \"pas un nombre\" ";

        String answer = authorize(broken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andReturn().getResponse().getContentAsString();

        assertThat(answer).doesNotContain(PAN);
        assertThat(logs.text()).doesNotContain(PAN);
    }

    @Test
    void an_unknown_channel_answers_400() throws Exception {
        String request = body(UUID.randomUUID().toString(), 100).replace("TERMINAL", "TELEPHONE");

        authorize(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void a_transaction_id_that_is_not_a_uuid_answers_400() throws Exception {
        mvc.perform(get(AUTHORIZATIONS + "/pas-un-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void a_wrong_http_method_keeps_the_problem_shape() throws Exception {
        mvc.perform(delete(AUTHORIZATIONS))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    // ── logs ────────────────────────────────────────────────────────────────

    @Test
    void the_logs_carry_the_transaction_id_but_never_the_card_data() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        authorize(body(transactionId, 20_000)).andExpect(status().isOk());

        // the decision is logged with this payment's transactionId (MDC), and never with the card data
        assertThat(logs.text()).contains("txn=" + transactionId + " Décision")
                .doesNotContain(PAN)
                .doesNotContainPattern(alone(CVV));   // the random transactionId may hold "987" by chance
    }

    // ── OTP of online payments (CFL-81) ─────────────────────────────────────

    @Test
    void an_online_payment_answers_otp_required_without_decision_fields() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        authorize(ecommerce(transactionId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(transactionId))
                .andExpect(jsonPath("$.status").value("OTP_REQUIRED"))
                .andExpect(jsonPath("$.maskedPan").value("497010******1234"))
                .andExpect(jsonPath("$.respondedAt").isString())
                .andExpect(jsonPath("$.refusalCode").doesNotExist())
                .andExpect(jsonPath("$.authorizationCode").doesNotExist())
                .andExpect(jsonPath("$.otp").doesNotExist());
    }

    @Test
    void the_same_transaction_sent_again_with_the_right_code_is_approved() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        authorize(ecommerce(transactionId, null)).andExpect(jsonPath("$.status").value("OTP_REQUIRED"));

        authorize(ecommerce(transactionId, OTP))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTORISEE"))
                .andExpect(jsonPath("$.authorizationCode").isString())
                .andExpect(jsonPath("$.refusalCode").doesNotExist());
    }

    @Test
    void three_wrong_codes_answer_otp_invalide() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        authorize(ecommerce(transactionId, null));

        authorize(ecommerce(transactionId, WRONG_OTP)).andExpect(jsonPath("$.status").value("OTP_REQUIRED"));
        authorize(ecommerce(transactionId, WRONG_OTP)).andExpect(jsonPath("$.status").value("OTP_REQUIRED"));
        authorize(ecommerce(transactionId, WRONG_OTP))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUSEE"))
                .andExpect(jsonPath("$.refusalCode").value("OTP_INVALIDE"))
                .andExpect(jsonPath("$.authorizationCode").doesNotExist());
    }

    @Test
    void a_badly_formed_otp_answers_400_without_quoting_it() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        for (String bad : new String[] {"12345", "1234567", "12a456"}) {
            String answer = authorize(ecommerce(transactionId, bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.errors.otp").exists())
                    .andReturn().getResponse().getContentAsString();

            assertThat(answer).doesNotContainPattern(alone(bad));   // the answer holds a random transactionId
        }
    }

    @Test
    void the_otp_never_appears_in_the_logs_even_in_debug() throws Exception {
        logs.close();
        logs = LogCapture.startWithDebug();   // Spring, Hibernate and our own DEBUG lines too
        String transactionId = UUID.randomUUID().toString();

        authorize(ecommerce(transactionId, null)).andExpect(jsonPath("$.status").value("OTP_REQUIRED"));
        authorize(ecommerce(transactionId, WRONG_OTP)).andExpect(jsonPath("$.status").value("OTP_REQUIRED"));
        authorize(ecommerce(transactionId, OTP)).andExpect(jsonPath("$.status").value("AUTORISEE"));

        String text = logs.text();
        // the whole path is logged, with this payment's transactionId...
        assertThat(text).contains("txn=" + transactionId + " OTP demandé",
                "txn=" + transactionId + " OTP faux",
                "txn=" + transactionId + " OTP correct");
        // ...but never the code that was generated, the wrong one typed, nor the card data
        assertThat(text).doesNotContain(PAN)
                .doesNotContainPattern(alone(OTP))
                .doesNotContainPattern(alone(WRONG_OTP))
                .doesNotContainPattern(alone(CVV));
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

    /** An online payment; otp null on the first call, then the code typed by the customer. */
    private static String ecommerce(String transactionId, String otp) {
        String otpField = otp == null ? "" : "\"otp\": \"" + otp + "\", ";
        return """
                { "transactionId": "%s", "amountMinor": 20000, "currency": "MAD",
                  "pan": "%s", "expiry": "12/27", "cvv": "%s", %s"channel": "ECOMMERCE",
                  "merchantId": "M-001", "merchantCountry": "MA", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(transactionId, PAN, CVV, otpField);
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
