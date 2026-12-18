package com.cartati.card.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.card.config.RabbitConfig;
import com.cartati.card.domain.OperationStatus;
import com.cartati.card.domain.OperationType;
import com.cartati.card.exception.InvalidEventException;
import com.cartati.card.service.CardOperationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-77: the card history. card.operation.recorded arrives on RabbitMQ (a test plays issuer-service and
 * publishes on the exchange "issuer"), card-service stores it once, and the cardholder app reads it with an
 * ownership check on X-User-Id.
 * DirtiesContext: the context is closed with its RabbitMQ container, so its listener does not keep
 * reconnecting while the next test classes run.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.outbox.enabled=false",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms"
})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext
class CardOperationsIntegrationTest {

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
    @Autowired CardOperationService operations;

    private String userId;
    private String holderId;
    private String cardId;
    private String maskedPan;

    @BeforeEach
    void aHolderWithACard() throws Exception {
        userId = UUID.randomUUID().toString();
        holderId = createHolder(userId);
        JsonNode card = issueCard(holderId);
        cardId = card.get("id").asText();
        maskedPan = card.get("maskedPan").asText();
    }

    // ── consumer ──────────────────────────────────────────────────────────────

    @Test
    void an_event_on_rabbitmq_becomes_one_line_of_history() throws Exception {
        UUID tx = UUID.randomUUID();
        publish(event(UUID.randomUUID(), tx, OperationType.AUTHORIZATION, OperationStatus.AUTORISEE, 45_000,
                "2026-12-10T10:00:00Z"));

        assertThat(waitForLines(tx, 1)).isTrue();
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM card_transactions WHERE operation_id = ?::uuid", tx.toString());
        assertThat(row.get("card_id").toString()).isEqualTo(cardId);
        assertThat(row.get("amount_cents")).isEqualTo(45_000L);
        assertThat(row.get("status")).isEqualTo("AUTORISEE");
        assertThat(row.get("merchant_id")).isEqualTo("MRC-0001");
        assertThat(row.get("currency")).isEqualTo("MAD");
    }

    @Test
    void the_same_message_delivered_twice_is_stored_once() throws Exception {
        UUID tx = UUID.randomUUID();
        Map<String, Object> once = event(UUID.randomUUID(), tx, OperationType.AUTHORIZATION,
                OperationStatus.AUTORISEE, 10_000, "2026-12-10T10:00:00Z");
        publish(once);
        publish(once);
        // one consumer reads in order: when the marker is stored, both copies were handled
        UUID marker = UUID.randomUUID();
        publish(event(UUID.randomUUID(), marker, OperationType.AUTHORIZATION, OperationStatus.AUTORISEE, 100,
                "2026-12-10T11:00:00Z"));

        assertThat(waitForLines(marker, 1)).isTrue();
        assertThat(lines(tx)).isEqualTo(1);
    }

    @Test
    void the_same_operation_under_a_new_event_id_is_stored_once() {
        UUID tx = UUID.randomUUID();
        boolean first = operations.record(record(UUID.randomUUID(), tx, OperationType.AUTHORIZATION,
                OperationStatus.AUTORISEE, null));
        boolean second = operations.record(record(UUID.randomUUID(), tx, OperationType.AUTHORIZATION,
                OperationStatus.AUTORISEE, null));

        assertThat(first).isTrue();
        assertThat(second).isFalse();
        assertThat(lines(tx)).isEqualTo(1);
    }

    @Test
    void an_event_for_an_unknown_card_goes_to_the_dead_letter_queue() throws Exception {
        UUID tx = UUID.randomUUID();
        Map<String, Object> unknownCard = event(UUID.randomUUID(), tx, OperationType.AUTHORIZATION,
                OperationStatus.AUTORISEE, 5_000, "2026-12-10T10:00:00Z");
        unknownCard.put("cardId", UUID.randomUUID().toString());
        publish(unknownCard);

        Message dead = receive(RabbitConfig.OPERATION_RECORDED_DLQ, tx.toString());
        assertThat(dead).isNotNull();
        assertThat(lines(tx)).isZero();
    }

    @Test
    void an_event_that_breaks_the_contract_is_refused() {
        // a reversal is always ANNULEE
        assertThatThrownBy(() -> operations.record(record(UUID.randomUUID(), UUID.randomUUID(),
                OperationType.REVERSAL, OperationStatus.AUTORISEE, null)))
                .isInstanceOf(InvalidEventException.class);
        // a refusal code only with REFUSEE
        assertThatThrownBy(() -> operations.record(record(UUID.randomUUID(), UUID.randomUUID(),
                OperationType.AUTHORIZATION, OperationStatus.AUTORISEE, "SOLDE_INSUFFISANT")))
                .isInstanceOf(InvalidEventException.class);
    }

    // ── GET /api/cardholders/{id}/operations ──────────────────────────────────

    @Test
    void the_holder_reads_their_history_newest_first_with_filters() throws Exception {
        UUID tx = UUID.randomUUID();
        UUID topup = UUID.randomUUID();
        record(tx, OperationType.AUTHORIZATION, OperationStatus.AUTORISEE, "2026-12-10T10:00:00Z");
        record(tx, OperationType.REVERSAL, OperationStatus.ANNULEE, "2026-12-10T10:00:05Z");
        record(topup, OperationType.TOPUP, OperationStatus.CREDITEE, "2026-11-20T09:00:00Z");

        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].type").value("REVERSAL"))
                .andExpect(jsonPath("$.content[0].maskedPan").value(maskedPan))
                .andExpect(jsonPath("$.content[2].type").value("TOPUP"))
                .andExpect(jsonPath("$.content[0].pan").doesNotExist());

        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("type", "TOPUP"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].operationId").value(topup.toString()));

        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("month", "2026-12"))
                .andExpect(jsonPath("$.totalElements").value(2));

        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("page", "1").param("size", "2"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    @Test
    void the_card_filter_only_accepts_the_holders_own_cards() throws Exception {
        String otherCard = issueCard(createHolder(UUID.randomUUID().toString())).get("id").asText();

        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("cardId", cardId))
                .andExpect(status().isOk());
        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("cardId", otherCard))
                .andExpect(status().isNotFound());
    }

    @Test
    void nobody_else_reads_the_history() throws Exception {
        mvc.perform(get("/api/cardholders/{id}/operations", holderId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(get("/api/cardholders/{id}/operations", holderId)
                        .header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void an_agent_reads_any_history() throws Exception {
        mvc.perform(get("/api/cardholders/{id}/operations", holderId)
                        .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", "AGENT"))
                .andExpect(status().isOk());
    }

    @Test
    void bad_paging_or_month_is_a_validation_error() throws Exception {
        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("size", "500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get("/api/cardholders/{id}/operations", holderId).header("X-User-Id", userId)
                        .param("month", "12-2026"))
                .andExpect(status().isBadRequest());
    }

    // ── GET /api/operations/{operationId} ─────────────────────────────────────

    @Test
    void the_detail_shows_the_other_lines_of_the_same_payment() throws Exception {
        UUID tx = UUID.randomUUID();
        record(tx, OperationType.AUTHORIZATION, OperationStatus.AUTORISEE, "2026-12-10T10:00:00Z");
        record(tx, OperationType.REVERSAL, OperationStatus.ANNULEE, "2026-12-10T10:00:05Z");

        mvc.perform(get("/api/operations/{id}", tx).param("type", "AUTHORIZATION").header("X-User-Id", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operation.type").value("AUTHORIZATION"))
                .andExpect(jsonPath("$.operation.maskedPan").value(maskedPan))
                .andExpect(jsonPath("$.related.length()").value(1))
                .andExpect(jsonPath("$.related[0].type").value("REVERSAL"));

        mvc.perform(get("/api/operations/{id}", tx).header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/operations/{id}", UUID.randomUUID()).header("X-User-Id", userId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OPERATION_NOT_FOUND"));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private void record(UUID operationId, OperationType type, OperationStatus status, String at) {
        CardOperationRecordedEvent e = new CardOperationRecordedEvent(UUID.randomUUID(),
                CardOperationRecordedEvent.TYPE, "1.0", Instant.parse(at), operationId,
                type == OperationType.TOPUP ? null : operationId, type, UUID.fromString(cardId), status, null,
                12_000L, "MAD", type == OperationType.TOPUP ? null : "MRC-0001", 88_000L);
        assertThat(operations.record(e)).isTrue();
    }

    private CardOperationRecordedEvent record(UUID eventId, UUID operationId, OperationType type,
                                              OperationStatus status, String refusalCode) {
        return new CardOperationRecordedEvent(eventId, CardOperationRecordedEvent.TYPE, "1.0",
                Instant.parse("2026-12-10T10:00:00Z"), operationId, operationId, type, UUID.fromString(cardId),
                status, refusalCode, 1_000L, "MAD", "MRC-0001", null);
    }

    private Map<String, Object> event(UUID eventId, UUID operationId, OperationType type, OperationStatus status,
                                      long amountMinor, String at) {
        Map<String, Object> e = new HashMap<>();
        e.put("eventId", eventId.toString());
        e.put("eventType", CardOperationRecordedEvent.TYPE);
        e.put("schemaVersion", "1.0");
        e.put("occurredAt", at);
        e.put("operationId", operationId.toString());
        e.put("transactionId", operationId.toString());
        e.put("type", type.name());
        e.put("cardId", cardId);
        e.put("status", status.name());
        e.put("amountMinor", amountMinor);
        e.put("currency", "MAD");
        e.put("merchantId", "MRC-0001");
        e.put("balanceAfterMinor", 955_000);
        return e;
    }

    /** Publishes like issuer-service: exchange "issuer", routing key card.operation.recorded, JSON, persistent. */
    private void publish(Map<String, Object> event) throws Exception {
        Message message = MessageBuilder.withBody(json.writeValueAsBytes(event))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setMessageId(event.get("eventId").toString())
                .build();
        rabbit.send(CardOperationRecordedEvent.EXCHANGE, CardOperationRecordedEvent.TYPE, message);
    }

    private int lines(UUID operationId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM card_transactions WHERE operation_id = ?::uuid",
                Integer.class, operationId.toString());
        return count == null ? 0 : count;
    }

    private boolean waitForLines(UUID operationId, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (lines(operationId) == expected) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    /** Next message of this operation in the queue (skips the others), waiting up to 15 s. */
    private Message receive(String queue, String operationId) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            Message message = rabbit.receive(queue, 1_000);
            if (message != null && json.readTree(message.getBody()).get("operationId").asText().equals(operationId)) {
                return message;
            }
        }
        return null;
    }

    private String createHolder(String user) throws Exception {
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", user,
                                "firstName", "Amina", "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(holder).get("id").asText();
    }

    private JsonNode issueCard(String holder) throws Exception {
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holder, "accountId", UUID.randomUUID()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(issued).get("card");
    }
}
