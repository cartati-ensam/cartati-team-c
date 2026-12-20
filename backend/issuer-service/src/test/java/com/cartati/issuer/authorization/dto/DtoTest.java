package com.cartati.issuer.authorization.dto;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

/**
 * The JSON messages of CFL-74, without Spring nor Docker (fast):
 * the card data never appears in toString(), the request rules of switch-issuer.yaml,
 * and the response leaves out empty fields.
 */
class DtoTest {

    private static final String PAN = "4970101234561234";
    private static final String CVV = "987";
    private static final String OTP = "456789";

    private static ValidatorFactory factory;
    private static Validator validator;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @BeforeAll
    static void startValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    // ── never the card data in a log ────────────────────────────────────────

    @Test
    void the_switch_request_never_shows_pan_cvv_or_otp() {
        String text = valid().toString();

        assertThat(text).doesNotContain(PAN, "12/27")
                .doesNotContainPattern(alone(CVV))
                .doesNotContainPattern(alone(OTP));
        assertThat(text).contains("transactionId=", "amountMinor=20000");
    }

    @Test
    void the_card_check_request_never_shows_pan_or_cvv() {
        String text = CardVerificationRequest.from(valid()).toString();

        // the random transactionId may hold "987" by chance: look for the CVV as a separate word
        assertThat(text).doesNotContain(PAN, "12/27").doesNotContainPattern(alone(CVV));
    }

    @Test
    void the_otp_is_not_forwarded_to_card_service() throws Exception {
        JsonNode sent = json.valueToTree(CardVerificationRequest.from(valid()));

        assertThat(sent.has("otp")).isFalse();
        assertThat(sent.get("pan").asText()).isEqualTo(PAN);   // the PAN itself is forwarded, on purpose
    }

    // ── request rules (switch-issuer.yaml) ──────────────────────────────────

    @Test
    void a_valid_request_has_no_error() {
        assertThat(validator.validate(valid())).isEmpty();
    }

    @Test
    void a_payment_without_cvv_nor_otp_is_valid() {
        AuthorizationRequest walletPayment = new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", PAN,
                "12/27", null, null, AuthorizationRequest.Channel.WALLET_QR, "M-001", null, Instant.now());

        assertThat(validator.validate(walletPayment)).isEmpty();
    }

    @Test
    void wrong_fields_are_refused() {
        AuthorizationRequest bad = new AuthorizationRequest(null, 0L, "mad", "1234", "13/27", "1234", "12",
                AuthorizationRequest.Channel.ECOMMERCE, "", "mar", null);

        assertThat(invalidFields(bad)).containsExactlyInAnyOrder(
                "transactionId", "amountMinor", "currency", "pan", "expiry", "cvv", "otp",
                "merchantId", "merchantCountry", "requestedAt");
    }

    @Test
    void a_merchant_id_longer_than_the_database_column_is_refused() {
        AuthorizationRequest bad = new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", PAN, "12/27",
                CVV, null, AuthorizationRequest.Channel.TERMINAL, "M".repeat(65), null, Instant.now());

        assertThat(invalidFields(bad)).containsExactly("merchantId");
    }

    // ── response (empty fields left out) ────────────────────────────────────

    @Test
    void an_approved_answer_has_no_refusal_code() throws Exception {
        AuthorizationResponse approved = new AuthorizationResponse(UUID.randomUUID(),
                AuthorizationStatus.AUTORISEE, null, "A1B2C3", "497010******1234", Instant.now());

        JsonNode body = json.valueToTree(approved);

        assertThat(body.has("refusalCode")).isFalse();
        assertThat(body.get("authorizationCode").asText()).isEqualTo("A1B2C3");
    }

    @Test
    void a_refused_answer_has_no_authorization_code() throws Exception {
        AuthorizationResponse refused = new AuthorizationResponse(UUID.randomUUID(),
                AuthorizationStatus.REFUSEE, RefusalCode.SOLDE_INSUFFISANT, null, "497010******1234",
                Instant.now());

        JsonNode body = json.valueToTree(refused);

        assertThat(body.has("authorizationCode")).isFalse();
        assertThat(body.get("refusalCode").asText()).isEqualTo("SOLDE_INSUFFISANT");
    }

    @Test
    void the_card_service_answer_is_read_even_with_unknown_fields() throws Exception {
        String answer = """
                { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "result": "BLOCKED",
                  "cardId": "11111111-2222-3333-4444-555555555555", "status": "BLOCKED",
                  "maskedPan": "497010******1234", "checkedAt": "2027-01-15T10:00:00Z",
                  "aNewFieldAddedLater": 42 }
                """;

        CardVerificationResponse response = json.readValue(answer, CardVerificationResponse.class);

        assertThat(response.result()).isEqualTo(CardCheckResult.BLOCKED);
        assertThat(response.accountId()).isNull();
    }

    @Test
    void single_use_is_read_and_absent_means_several_payments() throws Exception {   // CFL-129, contract 0.2.1
        String virtual = """
                { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "result": "OK",
                  "productType": "VIRTUAL", "singleUse": true }
                """;
        String classic = """
                { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "result": "OK", "productType": "CLASSIC" }
                """;

        assertThat(json.readValue(virtual, CardVerificationResponse.class).isSingleUse()).isTrue();
        assertThat(json.readValue(classic, CardVerificationResponse.class).isSingleUse()).isFalse();
        assertThat(json.readValue(virtual.replace("true", "false"), CardVerificationResponse.class).isSingleUse())
                .isFalse();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static AuthorizationRequest valid() {
        return new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", PAN, "12/27", CVV, OTP,
                AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now());
    }

    private static Set<String> invalidFields(AuthorizationRequest request) {
        return validator.validate(request).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }
}
