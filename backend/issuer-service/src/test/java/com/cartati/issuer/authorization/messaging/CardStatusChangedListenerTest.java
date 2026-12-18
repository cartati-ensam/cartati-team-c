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
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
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

/**
 * card.status.changed through a real RabbitMQ (CFL-157): the message is sent exactly like card-service's
 * OutboxRelay sends it (exchange "cards", routing key "card.status.changed", JSON, no Java type header),
 * and issuer-service's own queue and listener receive it.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.consumers.enabled=true",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms"
})
@Testcontainers
@Import(TestBeans.class)
class CardStatusChangedListenerTest {

    private static final Duration WAIT = Duration.ofSeconds(15);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthorizationService authorizations;
    @Autowired FakeCardService cardService;

    private final UUID cardId = UUID.randomUUID();
    private UUID accountId;

    @BeforeEach
    void emptyDeadLetterQueue() {
        admin.purgeQueue(CardStatusChangedEvent.DEAD_LETTER_QUEUE, false);
    }

    @BeforeEach
    void anAccount() {
        accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
    }

    @Test
    void a_message_from_card_service_fills_the_limits_of_the_card() {
        publish(json(UUID.randomUUID(), 1, 500_000L));

        waitUntil(() -> sequence() == 1L);
        assertThat(jdbc.queryForObject("SELECT daily_limit_cents FROM card_snapshots WHERE card_id = ?",
                Long.class, cardId)).isEqualTo(500_000L);
    }

    @Test
    void the_same_message_delivered_twice_is_applied_once() {
        UUID eventId = UUID.randomUUID();
        publish(json(eventId, 1, 500_000L));
        publish(json(eventId, 1, 500_000L));
        publish(json(UUID.randomUUID(), 2, 300_000L));   // marks the end: processed after the two above

        waitUntil(() -> sequence() == 2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId)).isEqualTo(1);
    }

    @Test
    void an_older_message_arriving_late_is_ignored() {
        publish(json(UUID.randomUUID(), 5, 100_000L));
        waitUntil(() -> sequence() == 5L);

        UUID late = UUID.randomUUID();
        publish(json(late, 3, 999_999L));
        waitUntil(() -> processed(late));

        assertThat(sequence()).isEqualTo(5L);
        assertThat(jdbc.queryForObject("SELECT daily_limit_cents FROM card_snapshots WHERE card_id = ?",
                Long.class, cardId)).isEqualTo(100_000L);
    }

    @Test
    void an_unreadable_message_goes_to_the_dead_letter_queue() {
        publish("{ this is not json");

        Message dead = rabbit.receive(CardStatusChangedEvent.DEAD_LETTER_QUEUE, WAIT.toMillis());

        assertThat(dead).isNotNull();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo("{ this is not json");
    }

    @Test
    void a_message_without_card_goes_to_the_dead_letter_queue_and_writes_nothing() {
        UUID eventId = UUID.randomUUID();
        String noCard = json(eventId, 1, 500_000L).replace("\"cardId\":\"" + cardId + "\",", "");

        publish(noCard);

        assertThat(rabbit.receive(CardStatusChangedEvent.DEAD_LETTER_QUEUE, WAIT.toMillis())).isNotNull();
        assertThat(processed(eventId)).isFalse();
    }

    @Test
    void once_the_limits_arrive_the_card_can_pay() {
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK,
                cardId, accountId, "CLASSIC", "ACTIVE", "497010******1234", Instant.now());

        // before the event: limits unknown, the payment is refused
        assertThat(authorizations.authorize(payment()).status()).isEqualTo(AuthorizationStatus.REFUSEE);

        publish(json(UUID.randomUUID(), 1, 500_000L));
        waitUntil(() -> sequence() == 1L);

        assertThat(authorizations.authorize(payment()).status()).isEqualTo(AuthorizationStatus.AUTORISEE);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Like card-service's OutboxRelay: JSON bytes, content type, message id and type, persistent. */
    private void publish(String body) {
        Message message = MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setMessageId(UUID.randomUUID().toString())
                .setType(CardStatusChangedEvent.TYPE)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        rabbit.send(CardStatusChangedEvent.EXCHANGE, CardStatusChangedEvent.TYPE, message);
    }

    /** A card.status.changed message as card-service writes it (schema 1.0). */
    private String json(UUID eventId, long sequence, long dailyLimit) {
        return """
                {"eventId":"%s","eventType":"card.status.changed","schemaVersion":"1.0",\
                "occurredAt":"2027-02-14T09:00:00Z","cardId":"%s","sequence":%d,"accountId":"%s",\
                "productType":"CLASSIC","status":"ACTIVE","dailyLimitMinor":%d,"monthlyLimitMinor":2000000}
                """.formatted(eventId, cardId, sequence, accountId, dailyLimit).strip();
    }

    private AuthorizationRequest payment() {
        return new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", "4970101234561234", "12/27", "123",
                null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }

    private long sequence() {
        Long sequence = jdbc.query("SELECT sequence FROM card_snapshots WHERE card_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, cardId);
        return sequence == null ? -1 : sequence;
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
