package com.cartati.issuer.authorization.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.TestBeans;
import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariDataSource;

/**
 * CFL-89: an authorization is answered in under 2 s, measured by the caller over real HTTP, also when
 * something is slow: card-service, an account locked by another payment, no free database connection.
 * In each case nothing is reserved. Uses the waits of production (500 ms).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.response-time.lock-timeout=500ms",
        "cartati.response-time.budget=1s",          // 2s in production: here a 1.2 s answer is "too slow"
        "spring.datasource.hikari.connection-timeout=500"
})
@AutoConfigureObservability(tracing = false)    // metrics are off in tests by default
@Testcontainers
@Import(TestBeans.class)
@ExtendWith(OutputCaptureExtension.class)
class ResponseTimeTest {

    private static final Logger log = LoggerFactory.getLogger(ResponseTimeTest.class);
    private static final Duration LIMIT = Duration.ofSeconds(2);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;
    @Autowired FakeCardService cardService;
    @Autowired HikariDataSource pool;

    private UUID accountId;
    private UUID cardId;

    @BeforeEach
    void newCardAndAccount() {
        accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 10000000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
        cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 10000000, 10000000, 0)
                """, cardId, accountId);
        cardService.behaviour = call -> answer(CardCheckResult.OK);
        authorize(UUID.randomUUID());   // the very first call also loads classes and opens connections
    }

    // ── normal payments ─────────────────────────────────────────────────────

    @Test
    void fifty_payments_are_all_answered_in_under_2_s() {
        List<Long> millis = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            Answer answer = authorize(UUID.randomUUID());
            assertThat(answer.status()).isEqualTo("AUTORISEE");
            millis.add(answer.duration().toMillis());
        }

        millis.sort(null);
        log.info("CFL-89 : 50 autorisations, médiane={} ms, p95={} ms, max={} ms",
                millis.get(24), millis.get(47), millis.get(49));
        assertThat(millis.get(49)).isLessThan(LIMIT.toMillis());
    }

    @Test
    void ten_identical_requests_at_the_same_time_debit_once_and_answer_the_same() throws Exception {
        long before = hold();
        UUID transactionId = UUID.randomUUID();
        // all ten pass the "already seen?" check before any of them is saved
        cardService.behaviour = call -> {
            pause(300);
            return answer(CardCheckResult.OK);
        };

        List<Answer> answers = together(10, () -> authorize(transactionId));

        Set<String> codes = new HashSet<>();
        for (Answer answer : answers) {
            assertThat(answer.status()).isEqualTo("AUTORISEE");
            assertThat(answer.duration()).isLessThan(LIMIT);
            codes.add(answer.body().get("authorizationCode").asText());
        }
        assertThat(codes).hasSize(1);
        assertThat(hold() - before).isEqualTo(1_000L);
        assertThat(ledgerLines(transactionId)).isEqualTo(1);
    }

    // ── when something is slow ──────────────────────────────────────────────

    @Test
    void a_card_service_that_does_not_answer_is_a_refusal_in_under_2_s() {
        // 200 ms to connect + 500 ms to read: the most CardServiceClient waits (CardServiceClientTest)
        cardService.behaviour = call -> {
            pause(700);
            throw new CardServiceUnavailableException("timeout");
        };

        assertRefusedInTime(authorize(UUID.randomUUID()));
    }

    @Test
    void a_locked_account_and_a_slow_card_service_are_a_refusal_in_under_2_s() {
        long before = hold();
        cardService.behaviour = call -> {
            pause(700);
            return answer(CardCheckResult.OK);
        };
        UUID transactionId = UUID.randomUUID();

        Answer answer = whileTheAccountIsLocked(() -> authorize(transactionId));

        assertRefusedInTime(answer);
        assertThat(hold()).isEqualTo(before);
        assertThat(ledgerLines(transactionId)).isZero();
        // card-service is told, without the available money: it could not be read
        JsonNode event = onlyEvent(transactionId);
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
        assertThat(event.get("refusalCode").asText()).isEqualTo("BANQUE_INDISPONIBLE");
        assertThat(event.has("balanceAfterMinor")).isFalse();
        // the account is free again: the same request keeps its answer, another payment passes
        assertThat(authorize(transactionId).status()).isEqualTo("REFUSEE");
        assertThat(authorize(UUID.randomUUID()).status()).isEqualTo("AUTORISEE");
    }

    @Test
    void a_blocked_card_on_a_locked_account_is_refused_in_under_2_s_too() {
        cardService.behaviour = call -> answer(CardCheckResult.BLOCKED);

        Answer answer = whileTheAccountIsLocked(() -> authorize(UUID.randomUUID()));

        assertThat(answer.status()).isEqualTo("REFUSEE");
        assertThat(answer.duration()).isLessThan(LIMIT);
    }

    @Test
    void the_right_code_on_a_locked_account_is_a_refusal_in_under_2_s() {
        long before = hold();
        UUID transactionId = UUID.randomUUID();
        assertThat(authorize(transactionId, "ECOMMERCE", null).status()).isEqualTo("OTP_REQUIRED");

        Answer answer = whileTheAccountIsLocked(
                () -> authorize(transactionId, "ECOMMERCE", FakeOtpCodeGenerator.CODE));

        assertRefusedInTime(answer);
        assertThat(hold()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM authorizations WHERE transaction_id = ?", String.class,
                transactionId)).isEqualTo("REFUSEE");
        assertThat(jdbc.queryForObject("SELECT code_encrypted FROM otp_challenges WHERE transaction_id = ?",
                String.class, transactionId)).isNull();
        assertThat(onlyEvent(transactionId).get("status").asText()).isEqualTo("REFUSEE");
    }

    @Test
    void a_refund_on_a_locked_account_is_refused_in_under_2_s_then_credited_by_a_retry() {   // CFL-110
        UUID transactionId = UUID.randomUUID();
        assertThat(authorize(transactionId).status()).isEqualTo("AUTORISEE");
        UUID refundId = UUID.randomUUID();

        assertRefusedInTime(whileTheAccountIsLocked(() -> refund(refundId, transactionId)));
        assertThat(ledgerLines(refundId)).isZero();

        // nothing was stored: the same refundId can still be credited
        assertThat(refund(refundId, transactionId).status()).isEqualTo("REMBOURSEE");
        assertThat(ledgerLines(refundId)).isEqualTo(1);
    }

    @Test
    void no_free_connection_is_an_error_in_under_2_s_and_debits_nothing() throws Exception {
        long before = hold();
        UUID transactionId = UUID.randomUUID();
        List<Connection> all = new ArrayList<>();
        Answer answer;
        try {
            for (int i = 0; i < pool.getMaximumPoolSize(); i++) {
                all.add(pool.getConnection());
            }
            // the limit of a payment never stays on a connection given back to the pool
            for (Connection connection : all) {
                try (ResultSet row = connection.createStatement().executeQuery("SHOW lock_timeout")) {
                    row.next();
                    assertThat(row.getString(1)).isEqualTo("0");
                }
            }
            answer = authorize(transactionId);
        } finally {
            for (Connection connection : all) {
                connection.close();
            }
        }

        assertThat(answer.http()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(answer.duration()).isLessThan(LIMIT);
        assertThat(hold()).isEqualTo(before);
        assertThat(ledgerLines(transactionId)).isZero();
    }

    @Test
    void an_answer_slower_than_the_budget_is_written_in_the_logs(CapturedOutput output) {
        cardService.behaviour = call -> {
            pause(700);
            return answer(CardCheckResult.OK);
        };
        assertThat(authorize(UUID.randomUUID()).status()).isEqualTo("AUTORISEE");
        assertThat(output).doesNotContain("Autorisation trop lente");

        whileTheAccountIsLocked(() -> authorize(UUID.randomUUID()));   // 700 ms + 500 ms

        assertThat(output).contains("Autorisation trop lente").doesNotContain("4970101234561234");
    }

    // ── the measure ─────────────────────────────────────────────────────────

    @Test
    void prometheus_shows_how_many_answers_took_less_than_2_s() {
        String metrics = http.getForObject("/actuator/prometheus", String.class);

        for (String limit : List.of("0.5", "1.0", "2.0")) {
            assertThat(metrics.lines()
                    .filter(line -> line.startsWith("http_server_requests_seconds_bucket"))
                    .filter(line -> line.contains("uri=\"/api/issuer/authorizations\""))
                    .filter(line -> line.contains("le=\"" + limit + "\"")))
                    .as("bucket %s s", limit).isNotEmpty();
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private record Answer(HttpStatus http, JsonNode body, Duration duration) {
        String status() {
            return body.path("status").asText();
        }
    }

    private Answer authorize(UUID transactionId) {
        return authorize(transactionId, "TERMINAL", null);
    }

    private Answer authorize(UUID transactionId, String channel, String otp) {
        Map<String, Object> body = new HashMap<>(Map.of("transactionId", transactionId, "amountMinor", 1_000,
                "currency", "MAD", "pan", "4970101234561234", "expiry", "12/27", "cvv", "123",
                "channel", channel, "merchantId", "M-001", "requestedAt", Instant.now().toString()));
        if (otp != null) {
            body.put("otp", otp);
        }
        return call("/api/issuer/authorizations", body);
    }

    private Answer refund(UUID refundId, UUID transactionId) {
        return call("/api/issuer/refunds", Map.of("refundId", refundId, "transactionId", transactionId,
                "amountMinor", 1_000, "currency", "MAD", "requestedAt", Instant.now().toString()));
    }

    private Answer call(String path, Map<String, Object> body) {
        long start = System.nanoTime();
        ResponseEntity<JsonNode> response = http.postForEntity(path, body, JsonNode.class);
        Duration duration = Duration.ofNanos(System.nanoTime() - start);
        return new Answer(HttpStatus.valueOf(response.getStatusCode().value()), response.getBody(), duration);
    }

    private static void assertRefusedInTime(Answer answer) {
        assertThat(answer.http()).isEqualTo(HttpStatus.OK);
        assertThat(answer.status()).isEqualTo("REFUSEE");
        assertThat(answer.body().get("refusalCode").asText()).isEqualTo("BANQUE_INDISPONIBLE");
        assertThat(answer.duration()).isLessThan(LIMIT);
    }

    /** Another payment holds the account all along the call. */
    private Answer whileTheAccountIsLocked(Supplier<Answer> call) {
        return transaction.execute(status -> {
            jdbc.queryForList("SELECT id FROM accounts WHERE id = ? FOR UPDATE", accountId);
            try {
                return CompletableFuture.supplyAsync(call).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new AssertionError("no answer while the account is locked", e);
            }
        });
    }

    private static List<Answer> together(int count, Supplier<Answer> call) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(count);
        try {
            List<CompletableFuture<Answer>> running = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                running.add(CompletableFuture.supplyAsync(call, threads));
            }
            List<Answer> answers = new ArrayList<>();
            for (CompletableFuture<Answer> one : running) {
                answers.add(one.get(20, TimeUnit.SECONDS));
            }
            return answers;
        } finally {
            threads.shutdownNow();
        }
    }

    private CardVerificationResponse answer(CardCheckResult result) {
        return new CardVerificationResponse(UUID.randomUUID(), result, cardId, accountId, "CLASSIC", "ACTIVE",
                "497010******1234", Instant.now());
    }

    private long hold() {
        return jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, accountId);
    }

    private int ledgerLines(UUID transactionId) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?", Integer.class,
                transactionId);
    }

    private JsonNode onlyEvent(UUID transactionId) {
        List<String> events = jdbc.queryForList(
                "SELECT payload::text FROM outbox_events WHERE payload->>'transactionId' = ?", String.class,
                transactionId.toString());
        assertThat(events).hasSize(1);
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(events.get(0));
        } catch (Exception e) {
            throw new AssertionError("not JSON", e);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
