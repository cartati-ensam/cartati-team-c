package com.cartati.issuer.authorization.web;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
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
import org.yaml.snakeyaml.Yaml;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.LevelResolver;
import com.atlassian.oai.validator.report.ValidationReport;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * CONTRACT TEST (CFL-74, CFL-81): every request sent and every answer of issuer-service is checked,
 * field by field, against contracts/switch-issuer.yaml (+ common/common.yaml): paths, HTTP codes,
 * required fields, types, formats (uuid, date-time), patterns (maskedPan, currency) and enum values.
 * If the code drifts from the contract, this test fails and blocks the merge.
 *
 * The contract files are a copy in src/test/resources/contracts (see the README there):
 * no contracts-v1.0 tag exists yet to download a fixed version.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class AuthorizationContractTest {

    private static final String SPEC = "/contracts/switch-issuer.yaml";
    private static final String AUTHORIZATIONS = "/api/issuer/authorizations";
    private static final String RFC_7807_EXTRA_MEMBERS = "validation.response.body.schema.additionalProperties";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    /** Checks the request AND the answer, strictly: no field outside the contract (200 answers). */
    private static OpenApiInteractionValidator contract;
    /**
     * For error answers (problem+json): same checks, but allows the extra members that RFC 7807 permits
     * ("instance" added by Spring, "errors" with the invalid field names). The contract says Problem is
     * "RFC 7807 problem details". Required fields, types and the code are still checked.
     */
    private static OpenApiInteractionValidator problemContract;
    /** Same as problemContract, but ignores the request: for the 400 tests, whose request is wrong on purpose. */
    private static OpenApiInteractionValidator problemContractForAnswersOnly;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;

    private UUID accountId;
    private UUID cardId;

    @BeforeAll
    static void loadContract() {
        String spec = AuthorizationContractTest.class.getResource(SPEC).toString();
        contract = OpenApiInteractionValidator.createForSpecificationUrl(spec).build();
        problemContract = OpenApiInteractionValidator.createForSpecificationUrl(spec)
                .withLevelResolver(LevelResolver.create()
                        .withLevel(RFC_7807_EXTRA_MEMBERS, ValidationReport.Level.IGNORE)
                        .build())
                .build();
        problemContractForAnswersOnly = OpenApiInteractionValidator.createForSpecificationUrl(spec)
                .withLevelResolver(LevelResolver.create()
                        .withLevel(RFC_7807_EXTRA_MEMBERS, ValidationReport.Level.IGNORE)
                        .withLevel("validation.request", ValidationReport.Level.IGNORE)
                        .build())
                .build();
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
    void approved_answer_follows_the_contract() throws Exception {
        authorize(body(UUID.randomUUID(), 20_000))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void refused_answer_follows_the_contract() throws Exception {
        cardServiceAnswers(CardCheckResult.BLOCKED);

        authorize(body(UUID.randomUUID(), 100))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void refusal_of_an_unknown_card_without_masked_pan_follows_the_contract() throws Exception {
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(),
                CardCheckResult.UNKNOWN_CARD, null, null, null, null, null, Instant.now());

        authorize(body(UUID.randomUUID(), 100))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void refusal_for_limit_and_balance_follows_the_contract() throws Exception {
        authorize(body(UUID.randomUUID(), 60_000))       // above the daily limit of 50 000
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void duplicate_answer_follows_the_contract() throws Exception {
        String request = body(UUID.randomUUID(), 20_000);
        authorize(request);

        authorize(request)
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void conflict_409_follows_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(body(transactionId, 20_000));

        authorize(body(transactionId, 99_999))
                .andExpect(status().isConflict())
                .andExpect(openApi().isValid(problemContract));
    }

    @Test
    void invalid_request_400_follows_the_contract() throws Exception {
        String badCvv = body(UUID.randomUUID(), 100).replace("\"cvv\": \"987\"", "\"cvv\": \"98\"");

        authorize(badCvv)
                .andExpect(status().isBadRequest())
                .andExpect(openApi().isValid(problemContractForAnswersOnly));
    }

    // ── OTP of online payments (CFL-81) ─────────────────────────────────────

    @Test
    void otp_required_answer_follows_the_contract() throws Exception {
        authorize(ecommerce(UUID.randomUUID(), null))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void resubmission_with_the_otp_and_its_answer_follow_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(ecommerce(transactionId, null));

        // the request with "otp" and the AUTORISEE answer are both checked
        authorize(ecommerce(transactionId, FakeOtpCodeGenerator.CODE))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void wrong_otp_answers_follow_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(ecommerce(transactionId, null));

        // still OTP_REQUIRED after a wrong code, then REFUSEE / OTP_INVALIDE after the last one
        authorize(ecommerce(transactionId, "731904")).andExpect(openApi().isValid(contract));
        authorize(ecommerce(transactionId, "731904")).andExpect(openApi().isValid(contract));
        authorize(ecommerce(transactionId, "731904"))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void status_of_a_payment_waiting_for_its_otp_follows_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(ecommerce(transactionId, null));

        mvc.perform(get(AUTHORIZATIONS + "/" + transactionId))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    // ── GET /api/issuer/authorizations/{transactionId} ──────────────────────

    @Test
    void reversal_answers_follow_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(body(transactionId, 10_000)).andExpect(status().isOk());

        for (UUID id : List.of(transactionId, transactionId, UUID.randomUUID())) {   // first, retry, unknown payment
            mvc.perform(post(AUTHORIZATIONS + "/{id}/reversal", id))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ANNULEE"))
                    .andExpect(jsonPath("$.authorizationCode").doesNotExist())
                    .andExpect(openApi().isValid(contract));
        }
    }

    @Test
    void an_authorization_after_its_reversal_follows_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        mvc.perform(post(AUTHORIZATIONS + "/{id}/reversal", transactionId)).andExpect(status().isOk());

        authorize(body(transactionId, 10_000))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUSEE"))
                .andExpect(jsonPath("$.refusalCode").value("BANQUE_INDISPONIBLE"))
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void reversal_of_an_invalid_transaction_id_400_follows_the_contract() throws Exception {
        mvc.perform(post(AUTHORIZATIONS + "/not-a-uuid/reversal"))
                .andExpect(status().isBadRequest())
                .andExpect(openApi().isValid(problemContractForAnswersOnly));
    }

    @Test
    void status_200_follows_the_contract() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(body(transactionId, 20_000));

        mvc.perform(get(AUTHORIZATIONS + "/" + transactionId))
                .andExpect(status().isOk())
                .andExpect(openApi().isValid(contract));
    }

    @Test
    void unknown_transaction_404_follows_the_contract() throws Exception {
        mvc.perform(get(AUTHORIZATIONS + "/" + UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(openApi().isValid(problemContract));
    }

    // ── the contract test can fail ──────────────────────────────────────────

    @Test
    void an_answer_outside_the_contract_is_rejected() {
        String wrong = """
                { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "status": "AUTORISEE",
                  "authorizationCode": "A1B2C3", "maskedPan": "4970101234561234",
                  "pan": "4970101234561234", "respondedAt": "2027-02-14T10:00:00Z" }
                """;
        SimpleResponse response = SimpleResponse.Builder.ok()
                .withContentType("application/json")
                .withBody(wrong)
                .build();

        ValidationReport report = contract.validateResponse(AUTHORIZATIONS, Request.Method.POST, response);

        // a full PAN in maskedPan (MaskedPan pattern, reached through allOf) and an extra "pan" field: both refused
        assertThat(report.hasErrors()).isTrue();
        assertThat(report.getMessages()).extracting(ValidationReport.Message::getKey)
                .contains("validation.response.body.schema.allOf",
                        "validation.response.body.schema.additionalProperties");
    }

    // ── our Java enums = the contract's enums ───────────────────────────────

    @Test
    void every_refusal_code_of_the_code_exists_in_the_contract() {
        assertThat(names(RefusalCode.values())).containsExactlyInAnyOrderElementsOf(commonEnum("RefusalCode"));
    }

    @Test
    void every_status_the_issuer_answers_exists_in_the_contract() {
        assertThat(commonEnum("TransactionStatus")).containsAll(names(AuthorizationStatus.values()));
    }

    @Test
    void the_channels_are_those_of_the_contract() {
        assertThat(names(AuthorizationRequest.Channel.values())).containsExactlyInAnyOrder(
                "ECOMMERCE", "TERMINAL", "WALLET_QR");
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions authorize(String json) throws Exception {
        return mvc.perform(post(AUTHORIZATIONS).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static String body(UUID transactionId, long amountMinor) {
        return """
                { "transactionId": "%s", "amountMinor": %d, "currency": "MAD",
                  "pan": "4970101234561234", "expiry": "12/27", "cvv": "987", "channel": "TERMINAL",
                  "merchantId": "M-001", "merchantCountry": "MA", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(transactionId, amountMinor);
    }

    /** An online payment as the switch sends it; otp null on the first call. */
    private static String ecommerce(UUID transactionId, String otp) {
        String otpField = otp == null ? "" : "\"otp\": \"" + otp + "\", ";
        return """
                { "transactionId": "%s", "amountMinor": 20000, "currency": "MAD",
                  "pan": "4970101234561234", "expiry": "12/27", "cvv": "987", %s"channel": "ECOMMERCE",
                  "merchantId": "M-001", "merchantCountry": "MA", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(transactionId, otpField);
    }

    private void cardServiceAnswers(CardCheckResult result) {
        cardService.behaviour = call -> new CardVerificationResponse(call.transactionId(), result, cardId, accountId,
                "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    /** The values of an enum of contracts/common/common.yaml (components.schemas.NAME.enum). */
    @SuppressWarnings("unchecked")
    private static List<String> commonEnum(String name) {
        try (InputStream in = AuthorizationContractTest.class.getResourceAsStream("/contracts/common/common.yaml")) {
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> schemas = (Map<String, Object>) ((Map<String, Object>) root.get("components")).get("schemas");
            return (List<String>) ((Map<String, Object>) schemas.get(name)).get("enum");
        } catch (Exception e) {
            throw new IllegalStateException("cannot read common.yaml", e);
        }
    }
}
