package com.cartati.issuer.reconciliation.messaging;

import static com.cartati.issuer.reconciliation.support.ClearingFiles.Line.capture;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.reconciliation.support.ClearingFiles;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * The whole chain (CFL-116): message in a real RabbitMQ, download over HTTP from a fake switch-service,
 * batch in a real PostgreSQL.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.consumers.enabled=true",
        "cartati.switch-service.load-balanced=false",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms"
})
@Testcontainers
class ClearingFileReadyListenerTest {

    private static final Duration WAIT = Duration.ofSeconds(15);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    private static HttpServer fakeSwitch;
    /** The only file the fake switch-service has; null: it answers 503. */
    private static volatile ClearingFiles served;

    @DynamicPropertySource
    static void startFakeSwitch(DynamicPropertyRegistry registry) throws IOException {
        fakeSwitch = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeSwitch.createContext("/", exchange -> {
            try (exchange) {
                ClearingFiles file = served;
                if (file == null || !file.path().equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, file.content().length);
                exchange.getResponseBody().write(file.content());
            }
        });
        fakeSwitch.start();
        String url = "http://localhost:" + fakeSwitch.getAddress().getPort();
        registry.add("cartati.switch-service.url", () -> url);
    }

    @AfterAll
    static void stopFakeSwitch() {
        fakeSwitch.stop(0);
    }

    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void reset() {
        served = null;
        admin.purgeQueue(ClearingFileReadyEvent.DEAD_LETTER_QUEUE, false);
    }

    @Test
    void the_event_starts_the_reconciliation_and_a_second_one_changes_nothing() {
        LocalDate day = LocalDate.of(2027, 3, 1);
        UUID payment = aPaymentOf(15_000, day);
        ClearingFiles file = ClearingFiles.of(day, capture(payment, 15_000));
        served = file;
        ClearingFileReadyEvent again = file.event();

        publish(file.event());
        publish(again);

        waitUntil(() -> processed(again.eventId()));
        assertThat(status(day)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT matched_count FROM recon_runs WHERE run_date = ?", Integer.class, day))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM clearing_records WHERE operation_id = ?",
                Integer.class, payment)).isEqualTo(1);
    }

    @Test
    void a_stopped_switch_sends_the_message_to_the_dead_letter_queue_and_it_can_be_replayed() {
        LocalDate day = LocalDate.of(2027, 3, 3);
        ClearingFiles file = ClearingFiles.of(day, capture(aPaymentOf(8_000, day), 8_000));

        publish(file.event());

        Message dead = rabbit.receive(ClearingFileReadyEvent.DEAD_LETTER_QUEUE, WAIT.toMillis());
        assertThat(dead).isNotNull();
        assertThat(status(day)).isEqualTo("FAILED");

        // switch-service is back, someone puts the same message back in the queue
        served = file;
        rabbit.send(ClearingFileReadyEvent.EXCHANGE, ClearingFileReadyEvent.TYPE, dead);

        waitUntil(() -> "COMPLETED".equals(status(day)));
    }

    @Test
    void an_unreadable_message_goes_to_the_dead_letter_queue() {
        send("{ this is not json");

        assertThat(rabbit.receive(ClearingFileReadyEvent.DEAD_LETTER_QUEUE, WAIT.toMillis())).isNotNull();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void publish(ClearingFileReadyEvent event) {
        try {
            send(json.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Like an outbox relay: JSON bytes, no Java type header. */
    private void send(String body) {
        rabbit.send(ClearingFileReadyEvent.EXCHANGE, ClearingFileReadyEvent.TYPE,
                MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                        .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
    }

    /** A payment approved that day: its money is reserved, so its capture can be debited. */
    private UUID aPaymentOf(long amountCents, LocalDate day) {
        UUID account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, hold_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, ?, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class, amountCents);
        UUID transactionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, card_id, amount_cents, currency, merchant_id,
                                            pan_masked, status, authorization_code)
                VALUES (?, ?, gen_random_uuid(), ?, 'MAD', 'M-001', '497010******1234', 'AUTORISEE', 'A00001')
                """, transactionId, account, amountCents);
        jdbc.update("""
                INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents, created_at)
                VALUES (?, ?, ?, 'DEBIT', ?, ?)
                """, account, transactionId, transactionId, amountCents, day.atTime(12, 0).atOffset(ZoneOffset.UTC));
        return transactionId;
    }

    private String status(LocalDate day) {
        return jdbc.query("SELECT status FROM recon_runs WHERE run_date = ?",
                rs -> rs.next() ? rs.getString(1) : null, day);
    }

    private boolean processed(UUID eventId) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId) == 1;
    }

    /** The listener works on its own thread: wait for its result, at most 15 s. */
    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("still not done after " + WAIT.toSeconds() + " s");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted", e);
            }
        }
    }
}
