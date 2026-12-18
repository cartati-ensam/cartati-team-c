package com.cartati.issuer.authorization.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.TestBeans;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-158, the sending: OutboxRelay takes the events of outbox_events to a real RabbitMQ, on the exchange
 * "issuer" with the routing key card.operation.recorded, the way card-service's queue receives them (CFL-77).
 * The test plays card-service: its own queue, bound to the exchange like card-service's.
 */
@Testcontainers
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.outbox.enabled=true",
        "cartati.outbox.poll-ms=100"
})
@Import(TestBeans.class)
// The relay runs on its own thread: close this context at the end of the class, while its database and
// RabbitMQ still exist, instead of keeping it running against stopped containers until the JVM exits.
@DirtiesContext
class OutboxRelayTest {

    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final String TEST_QUEUE = "test.card.operation.recorded";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired AuthorizationService authorizations;
    @Autowired FakeCardService cardService;

    private UUID cardId;

    /** Like card-service: a queue bound to "issuer" (declared by issuer-service) with the routing key. */
    @BeforeEach
    void aQueueLikeCardService() {
        Queue queue = new Queue(TEST_QUEUE, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue)
                .to(new TopicExchange(CardOperationRecordedEvent.EXCHANGE, true, false))
                .with(CardOperationRecordedEvent.TYPE));
        admin.purgeQueue(TEST_QUEUE, false);
    }

    @BeforeEach
    void aCardWithMoney() {
        UUID accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
        cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 50000, 200000, 0)
                """, cardId, accountId);
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK,
                cardId, accountId, "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
    }

    @Test
    void the_event_of_a_payment_reaches_card_service_and_is_marked_sent() {
        AuthorizationRequest request = payment();

        assertThat(authorizations.authorize(request).status()).isEqualTo(AuthorizationStatus.AUTORISEE);

        Message message = receiveEventOf(request.transactionId());
        JsonNode event = read(message);
        assertThat(event.get("eventType").asText()).isEqualTo("card.operation.recorded");
        assertThat(event.get("cardId").asText()).isEqualTo(cardId.toString());
        assertThat(event.get("status").asText()).isEqualTo("AUTORISEE");
        assertThat(event.get("amountMinor").asLong()).isEqualTo(20_000L);

        // the headers card-service's OutboxRelay sends too: JSON, message id = eventId, persistent
        MessageProperties properties = message.getMessageProperties();
        assertThat(properties.getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(properties.getMessageId()).isEqualTo(event.get("eventId").asText());
        assertThat(properties.getType()).isEqualTo("card.operation.recorded");
        assertThat(properties.getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);

        waitUntil(() -> publishedAt(event.get("eventId").asText()) != null);
    }

    @Test
    void the_events_leave_in_order_the_relay_stops_at_the_first_failure() {
        UUID blocking = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();
        // one statement, so the relay sees both rows at once: an event nobody can route, then a good one
        jdbc.update("""
                INSERT INTO outbox_events (id, event_type, payload, created_at) VALUES
                  (?, 'unknown.event', '{}'::jsonb, now() - interval '1 hour'),
                  (?, 'card.operation.recorded', ?::jsonb, now())
                """, blocking, next, "{\"transactionId\":\"" + transactionId + "\"}");
        try {
            pause(1_000);   // about 10 passes of the relay
            assertThat(publishedAt(next.toString())).isNull();
            assertThat(publishedAt(blocking.toString())).isNull();
        } finally {
            jdbc.update("DELETE FROM outbox_events WHERE id = ?", blocking);
        }

        // the way is free: the next event leaves
        waitUntil(() -> publishedAt(next.toString()) != null);
        assertThat(receiveEventOf(transactionId)).isNotNull();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static AuthorizationRequest payment() {
        return new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", "4970101234561234", "12/27", "123",
                null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    /** The message of this payment on the test queue; a late message of another test is skipped. */
    private Message receiveEventOf(UUID transactionId) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            Message message = rabbit.receive(TEST_QUEUE, 1_000);
            if (message != null && transactionId.toString().equals(read(message).path("transactionId").asText())) {
                return message;
            }
        }
        throw new AssertionError("no message for " + transactionId + " after " + WAIT.toSeconds() + " s");
    }

    /** PostgreSQL gives JSONB back in its own layout ("a": "b"): compare the JSON, never the text. */
    private JsonNode read(Message message) {
        try {
            return json.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new AssertionError("not JSON", e);
        }
    }

    private Instant publishedAt(String eventId) {
        return jdbc.query("SELECT published_at FROM outbox_events WHERE id = ?::uuid",
                rs -> rs.next() ? rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant() : null,
                eventId);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }

    /** The relay works on its own thread: wait for its result, at most 15 s. */
    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("still not done after " + WAIT.toSeconds() + " s");
            }
            pause(50);
        }
    }
}
