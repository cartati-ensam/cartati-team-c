package com.cartati.issuer.authorization.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-158: which decisions write card.operation.recorded to outbox_events, and what the message says
 * (contracts/events/card.operation.recorded.schema.json). No RabbitMQ here: the relay is off in the tests,
 * so the events stay in the table where they are read. OutboxRelayTest covers the sending.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class CardOperationOutboxTest {

    private static final String PAN = "4970101234561234";
    private static final String MASKED_PAN = "497010******1234";
    private static final String OTP = FakeOtpCodeGenerator.CODE;

    /** Every field the schema allows, refusalCode added on a refusal. */
    private static final List<String> APPROVAL_FIELDS = List.of("eventId", "eventType", "schemaVersion",
            "occurredAt", "operationId", "transactionId", "type", "cardId", "status", "amountMinor", "currency",
            "merchantId", "balanceAfterMinor");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService service;
    @Autowired CardOperationPublisher publisher;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeCardService cardService;
    @Autowired TestClock clock;
    @Autowired ObjectMapper json;

    private UUID accountId;
    private UUID cardId;

    /** 1 000,00 MAD on the account, daily limit 500,00 MAD. */
    @BeforeEach
    void newCardAndAccount() {
        clock.reset();
        accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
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

    // ── what the message says ───────────────────────────────────────────────

    @Test
    void an_approved_payment_writes_one_event_with_the_fields_of_the_schema() throws Exception {
        AuthorizationRequest request = payment(20_000L);

        service.authorize(request);

        List<JsonNode> events = events(request);
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(fieldNames(event)).containsExactlyInAnyOrderElementsOf(APPROVAL_FIELDS);
        assertThat(event.get("eventType").asText()).isEqualTo("card.operation.recorded");
        assertThat(event.get("schemaVersion").asText()).isEqualTo("1.0");
        assertThat(event.get("occurredAt").asText()).isEqualTo("2027-02-14T10:00:00Z");
        assertThat(event.get("operationId").asText()).isEqualTo(request.transactionId().toString());
        assertThat(event.get("transactionId").asText()).isEqualTo(request.transactionId().toString());
        assertThat(event.get("type").asText()).isEqualTo("AUTHORIZATION");
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
        assertThat(event.get("status").asText()).isEqualTo("AUTORISEE");
        assertThat(event.get("amountMinor").isIntegralNumber()).isTrue();
        assertThat(event.get("amountMinor").asLong()).isEqualTo(20_000L);
        assertThat(event.get("currency").asText()).isEqualTo("MAD");
        assertThat(event.get("merchantId").asText()).isEqualTo("M-001");
    }

    @Test
    void the_event_id_is_the_id_of_the_outbox_row_and_the_row_waits_to_be_sent() {
        AuthorizationRequest request = payment(20_000L);

        service.authorize(request);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT id, event_type, payload->>'eventId' AS event_id, published_at
                FROM outbox_events WHERE payload->>'transactionId' = ?
                """, request.transactionId().toString());
        assertThat(row.get("event_type")).isEqualTo("card.operation.recorded");
        assertThat(row.get("event_id")).isEqualTo(row.get("id").toString());
        assertThat(row.get("published_at")).isNull();
    }

    @Test
    void the_event_never_carries_the_card_number_the_cvv_or_the_otp() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        service.authorize(withOtp(request, OTP));

        String payload = payload(request);
        assertThat(payload).doesNotContain(PAN).doesNotContain(MASKED_PAN);
        // the exact list of fields: no pan, maskedPan, cvv, expiry or otp, whatever their value
        assertThat(fieldNames(events(request).get(0)))
                .containsExactlyInAnyOrderElementsOf(APPROVAL_FIELDS);
    }

    // ── refusals ────────────────────────────────────────────────────────────

    @Test
    void a_refusal_on_a_known_card_writes_one_event_with_its_reason() {
        AuthorizationRequest request = payment(150_000L);   // more than the balance (and the daily limit)

        service.authorize(request);

        JsonNode event = single(request);
        assertThat(event.get("status").asText()).isEqualTo("REFUSEE");
        assertThat(event.get("refusalCode").asText()).isEqualTo("PLAFOND_DEPASSE");
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
    }

    @Test
    void a_blocked_card_writes_one_event_card_bloquee() {
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest request = payment(100L);

        service.authorize(request);

        JsonNode event = single(request);
        assertThat(event.get("status").asText()).isEqualTo("REFUSEE");
        assertThat(event.get("refusalCode").asText()).isEqualTo("CARTE_BLOQUEE");
    }

    @Test
    void an_unknown_card_writes_no_event() {
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(),
                CardCheckResult.UNKNOWN_CARD, null, null, null, null, null, Instant.now());
        AuthorizationRequest request = payment(100L);

        assertThat(service.authorize(request).status()).isEqualTo(AuthorizationStatus.REFUSEE);

        assertThat(events(request)).isEmpty();
    }

    @Test
    void card_service_down_writes_no_event() {
        cardService.behaviour = call -> {
            throw new CardServiceUnavailableException("timeout");
        };
        AuthorizationRequest request = payment(100L);

        assertThat(service.authorize(request).status()).isEqualTo(AuthorizationStatus.REFUSEE);

        assertThat(events(request)).isEmpty();
    }

    // ── online payments (OTP) ───────────────────────────────────────────────

    @Test
    void no_event_while_the_payment_waits_for_its_code_one_when_it_is_approved() {
        AuthorizationRequest request = ecommerce(20_000L);

        assertThat(service.authorize(request).status()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(events(request)).isEmpty();

        assertThat(service.authorize(withOtp(request, "000001")).status())
                .isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(events(request)).isEmpty();

        assertThat(service.authorize(withOtp(request, OTP)).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(single(request).get("status").asText()).isEqualTo("AUTORISEE");
    }

    @Test
    void the_last_wrong_code_writes_one_refusal_and_nothing_more_after() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        service.authorize(withOtp(request, "000001"));
        service.authorize(withOtp(request, "000002"));
        assertThat(events(request)).isEmpty();
        assertThat(service.authorize(withOtp(request, "000003")).status()).isEqualTo(AuthorizationStatus.REFUSEE);

        JsonNode event = single(request);
        assertThat(event.get("status").asText()).isEqualTo("REFUSEE");
        assertThat(event.get("refusalCode").asText()).isEqualTo("OTP_INVALIDE");

        // the payment is over: the right code sent now gets the stored answer, and no second event
        service.authorize(withOtp(request, OTP));
        assertThat(events(request)).hasSize(1);
    }

    @Test
    void a_card_blocked_while_the_code_is_typed_writes_one_refusal_on_that_card() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        cardServiceAnswers(CardCheckResult.BLOCKED);

        service.authorize(withOtp(request, OTP));

        JsonNode event = single(request);
        assertThat(event.get("refusalCode").asText()).isEqualTo("CARTE_BLOQUEE");
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
    }

    @Test
    void the_occurred_at_is_the_moment_of_the_decision() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        clock.advance(Duration.ofMinutes(2));

        service.authorize(withOtp(request, OTP));

        assertThat(single(request).get("occurredAt").asText()).isEqualTo("2027-02-14T10:02:00Z");
    }

    // ── balanceAfterMinor: the available money after the decision ─────────

    @Test
    void an_approval_sends_the_available_money_after_the_reservation_not_the_balance() {
        AuthorizationRequest request = payment(20_000L);

        service.authorize(request);

        // 1 000 − 200 reserved = 800 available; the balance itself is still 1 000 (it moves at the capture)
        assertThat(single(request).get("balanceAfterMinor").asLong()).isEqualTo(80_000L);
        assertThat(jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, accountId))
                .isEqualTo(100_000L);
    }

    @Test
    void money_already_reserved_by_an_earlier_payment_is_not_available() {
        service.authorize(payment(10_000L));
        AuthorizationRequest second = payment(20_000L);

        service.authorize(second);

        assertThat(single(second).get("balanceAfterMinor").asLong()).isEqualTo(70_000L);
    }

    @Test
    void a_refusal_sends_the_available_money_unchanged() {
        service.authorize(payment(10_000L));                  // 900 available
        AuthorizationRequest refused = payment(150_000L);      // over the limit

        service.authorize(refused);

        JsonNode event = single(refused);
        assertThat(event.get("refusalCode").asText()).isEqualTo("PLAFOND_DEPASSE");
        assertThat(event.get("balanceAfterMinor").asLong()).isEqualTo(90_000L);
    }

    @Test
    void a_blocked_card_sends_the_available_money_of_its_account() {
        cardServiceAnswers(CardCheckResult.BLOCKED);
        AuthorizationRequest request = payment(100L);

        service.authorize(request);

        assertThat(single(request).get("balanceAfterMinor").asLong()).isEqualTo(100_000L);
    }

    @Test
    void an_online_payment_sends_the_available_money_once_approved_by_its_code() {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);

        service.authorize(withOtp(request, OTP));

        assertThat(single(request).get("balanceAfterMinor").asLong()).isEqualTo(80_000L);
    }

    @Test
    void a_refusal_on_the_code_finds_the_account_through_the_card() {
        // the authorization is saved WITHOUT account on an OTP refusal: the account comes from card_snapshots
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        service.authorize(withOtp(request, "000001"));
        service.authorize(withOtp(request, "000002"));

        service.authorize(withOtp(request, "000003"));

        JsonNode event = single(request);
        assertThat(event.get("refusalCode").asText()).isEqualTo("OTP_INVALIDE");
        assertThat(event.get("balanceAfterMinor").asLong()).isEqualTo(100_000L);
    }

    @Test
    void an_unknown_account_leaves_the_field_out() {
        // card-service knows the card, but neither its account nor its limits are known here
        UUID strangerCard = UUID.randomUUID();
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK,
                strangerCard, UUID.randomUUID(), "CLASSIC", "ACTIVE", MASKED_PAN, Instant.now());
        AuthorizationRequest request = payment(100L);

        service.authorize(request);

        JsonNode event = single(request);
        assertThat(event.get("status").asText()).isEqualTo("REFUSEE");
        assertThat(event.has("balanceAfterMinor")).isFalse();
    }

    @Test
    void an_account_in_another_currency_leaves_the_field_out() {
        AuthorizationRequest request = new AuthorizationRequest(UUID.randomUUID(), 100L, "EUR", PAN, "12/27",
                "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());

        service.authorize(request);

        JsonNode event = single(request);
        assertThat(event.get("refusalCode").asText()).isEqualTo("SOLDE_INSUFFISANT");
        assertThat(event.has("balanceAfterMinor")).isFalse();
    }

    @Test
    void two_payments_at_the_same_time_each_send_the_figure_after_their_own_reservation() throws Exception {
        // card-service is slow, so both payments reach the account lock together: one waits for the other
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer();
        };
        AuthorizationRequest first = payment(10_000L);
        AuthorizationRequest second = payment(20_000L);

        CompletableFuture<?> a = CompletableFuture.supplyAsync(() -> service.authorize(first));
        CompletableFuture<?> b = CompletableFuture.supplyAsync(() -> service.authorize(second));
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);

        // the one that ran second sees both reservations (700), the other only its own: 900 or 800
        List<Long> figures = List.of(single(first).get("balanceAfterMinor").asLong(),
                single(second).get("balanceAfterMinor").asLong());
        assertThat(figures).isIn(List.of(90_000L, 70_000L),    // first, then second
                                 List.of(70_000L, 80_000L));   // second, then first
    }

    // ── duplicates ──────────────────────────────────────────────────────────

    @Test
    void the_same_request_twice_writes_one_event() {
        AuthorizationRequest request = payment(20_000L);

        service.authorize(request);
        service.authorize(request);

        assertThat(events(request)).hasSize(1);
    }

    @Test
    void two_identical_requests_at_the_same_time_write_one_event() throws Exception {
        // card-service is slow, so both requests pass the "already seen?" check before any save
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer();
        };
        AuthorizationRequest request = payment(20_000L);

        CompletableFuture<?> first = CompletableFuture.supplyAsync(() -> service.authorize(request));
        CompletableFuture<?> second = CompletableFuture.supplyAsync(() -> service.authorize(request));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);

        assertThat(events(request)).hasSize(1);
    }

    @Test
    void the_right_code_sent_twice_at_the_same_time_writes_one_event() throws Exception {
        AuthorizationRequest request = ecommerce(20_000L);
        service.authorize(request);
        // card-service is slow, so both answers pass the "waiting for a code?" check: the second one finds
        // the payment already decided under the lock, and must not write a second event
        cardService.behaviour = call -> {
            pause(300);
            return okAnswer();
        };

        CompletableFuture<?> first = CompletableFuture.supplyAsync(() -> service.authorize(withOtp(request, OTP)));
        CompletableFuture<?> second = CompletableFuture.supplyAsync(() -> service.authorize(withOtp(request, OTP)));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);

        assertThat(single(request).get("status").asText()).isEqualTo("AUTORISEE");
    }

    // ── the guarantee ───────────────────────────────────────────────────────

    @Test
    void the_publisher_refuses_to_work_outside_the_transaction_of_a_decision() {
        Authorization decided = Authorization.approved(UUID.randomUUID(), accountId, cardId, 100L, "MAD",
                "M-001", MASKED_PAN, "ABC123", Instant.now());

        assertThatThrownBy(() -> publisher.authorizationDecided(decided))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE payload->>'transactionId' = ?",
                Integer.class, decided.getTransactionId().toString())).isZero();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private AuthorizationRequest payment(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", PAN, "12/27", "123", null,
                AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private AuthorizationRequest ecommerce(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", PAN, "12/27", "123", null,
                AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now());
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

    private CardVerificationResponse okAnswer() {
        return new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK, cardId, accountId, "CLASSIC",
                "ACTIVE", MASKED_PAN, Instant.now());
    }

    /** The card.operation.recorded events of this payment, as stored in outbox_events. */
    private List<JsonNode> events(AuthorizationRequest request) {
        return jdbc.queryForList("""
                SELECT payload::text FROM outbox_events
                WHERE event_type = 'card.operation.recorded' AND payload->>'transactionId' = ?
                """, String.class, request.transactionId().toString())
                .stream().map(this::read).toList();
    }

    private JsonNode single(AuthorizationRequest request) {
        List<JsonNode> events = events(request);
        assertThat(events).hasSize(1);
        return events.get(0);
    }

    private String payload(AuthorizationRequest request) {
        return jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE payload->>'transactionId' = ?",
                String.class, request.transactionId().toString());
    }

    private JsonNode read(String payload) {
        try {
            return json.readTree(payload);
        } catch (Exception e) {
            throw new AssertionError("not JSON: " + payload, e);
        }
    }

    private static List<String> fieldNames(JsonNode event) {
        List<String> names = new ArrayList<>();
        event.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
