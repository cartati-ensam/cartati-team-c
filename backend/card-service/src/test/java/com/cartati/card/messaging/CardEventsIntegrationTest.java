package com.cartati.card.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * card.status.changed really reaches RabbitMQ: exchange "cards", routing key "card.status.changed"
 * (contracts/events). A test queue plays issuer-service.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false",
        "cartati.outbox.enabled=true",
        "cartati.outbox.poll-ms=100"
})
@AutoConfigureMockMvc
@Testcontainers
class CardEventsIntegrationTest {

    private static final String QUEUE = "test.card.status.changed";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;

    @BeforeEach
    void bindATestQueue() {
        Queue queue = new Queue(QUEUE, false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue)
                .to(new TopicExchange(CardEventPublisher.CARDS_EXCHANGE)).with(CardStatusChangedEvent.TYPE));
        admin.purgeQueue(QUEUE, false);
    }

    @Test
    void issuing_then_blocking_a_card_sends_two_events_in_order() throws Exception {
        String cardId = issueCard();
        mvc.perform(post("/api/cards/{id}/block", cardId)
                .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", "AGENT"))
                .andExpect(status().isOk());

        JsonNode issued = receiveFor(cardId);
        JsonNode blocked = receiveFor(cardId);

        assertThat(issued.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(blocked.get("status").asText()).isEqualTo("BLOCKED");
        assertThat(blocked.get("sequence").asLong()).isGreaterThan(issued.get("sequence").asLong());
    }

    @Test
    void the_message_carries_its_id_type_and_json_and_is_marked_published() throws Exception {
        String cardId = issueCard();

        Message message = receiveMessageFor(cardId);
        JsonNode event = json.readTree(new String(message.getBody(), StandardCharsets.UTF_8));

        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(event.get("eventId").asText());
        assertThat(message.getMessageProperties().getType()).isEqualTo("card.status.changed");
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getReceivedExchange()).isEqualTo("cards");
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("card.status.changed");

        // the relay marks the row right after RabbitMQ confirmed, in the same run
        assertThat(publishedWithin(event.get("eventId").asText(), 5_000)).isTrue();
    }

    private boolean publishedWithin(String eventId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Boolean published = jdbc.queryForObject(
                    "SELECT published_at IS NOT NULL FROM outbox_events WHERE id = ?::uuid", Boolean.class, eventId);
            if (Boolean.TRUE.equals(published)) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    private String issueCard() throws Exception {
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID(),
                                "firstName", "Amina", "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andReturn().getResponse().getContentAsString();
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "holderId", json.readTree(holder).get("id").asText(),
                                "accountId", UUID.randomUUID()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(issued).get("card").get("id").asText();
    }

    private JsonNode receiveFor(String cardId) throws Exception {
        return json.readTree(new String(receiveMessageFor(cardId).getBody(), StandardCharsets.UTF_8));
    }

    /** Next message of this card (skips other tests' cards), waiting up to 10 s. */
    private Message receiveMessageFor(String cardId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Message message = rabbit.receive(QUEUE, 1_000);
            if (message != null
                    && json.readTree(message.getBody()).get("cardId").asText().equals(cardId)) {
                return message;
            }
        }
        throw new AssertionError("no card.status.changed received for card " + cardId);
    }
}
