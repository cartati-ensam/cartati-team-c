package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Block, unblock, opposition and limits (CFL-72), and the card.status.changed events they write to the
 * outbox. RabbitMQ is off here (cartati.outbox.enabled=false): the events stay in outbox_events, where we
 * read them. Sending them is tested in CardEventsIntegrationTest.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class CardControlIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private String cardId;
    private String accountId;
    private String pan;
    private String cvv;
    private String expiry;

    @BeforeEach
    void issueACard() throws Exception {
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        accountId = UUID.randomUUID().toString();
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "holderId", json.readTree(holder).get("id").asText(), "accountId", accountId))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = json.readTree(issued);
        cardId = body.get("card").get("id").asText();
        pan = body.get("pan").asText();
        cvv = body.get("cvv").asText();
        YearMonth exp = YearMonth.of(body.get("card").get("expiryYear").asInt(),
                body.get("card").get("expiryMonth").asInt());
        expiry = String.format("%02d/%02d", exp.getMonthValue(), exp.getYear() % 100);
    }

    // ── issuance ──────────────────────────────────────────────────────────────

    @Test
    void a_new_card_gets_the_default_limits_and_an_event() throws Exception {
        mvc.perform(get("/api/cards/{id}/limits", cardId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cardId").value(cardId))
                .andExpect(jsonPath("$.dailyLimitMinor").value(500_000))
                .andExpect(jsonPath("$.monthlyLimitMinor").value(2_000_000));

        List<JsonNode> events = events();
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(event.get("eventType").asText()).isEqualTo("card.status.changed");
        assertThat(event.get("schemaVersion").asText()).isEqualTo("1.0");
        assertThat(event.get("cardId").asText()).isEqualTo(cardId);
        assertThat(event.get("accountId").asText()).isEqualTo(accountId);
        assertThat(event.get("productType").asText()).isEqualTo("CLASSIC");
        assertThat(event.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(event.get("sequence").asLong()).isEqualTo(cardVersion());
        assertThat(event.get("dailyLimitMinor").asLong()).isEqualTo(500_000);
        assertThat(event.get("monthlyLimitMinor").asLong()).isEqualTo(2_000_000);
        assertThat(event.get("occurredAt").asText()).endsWith("Z");
        assertThat(event.has("maxBalanceMinor")).isFalse();   // PREPAID only
        assertThat(event.has("reason")).isFalse();
    }

    @Test
    void an_event_has_exactly_the_fields_of_the_contract_and_never_the_card_number() throws Exception {
        JsonNode event = events().get(0);
        List<String> allowed = List.of("eventId", "eventType", "schemaVersion", "occurredAt", "cardId", "sequence",
                "accountId", "productType", "status", "reason", "dailyLimitMinor", "monthlyLimitMinor",
                "maxBalanceMinor");
        // no other field (so no pan, no cvv field), and the number itself appears nowhere.
        // (the CVV value is not searched: 3 digits can appear by chance inside a UUID or a date)
        event.fieldNames().forEachRemaining(name -> assertThat(allowed).contains(name));
        assertThat(event.toString()).doesNotContain(pan);
    }

    // ── block, unblock, opposition ────────────────────────────────────────────

    @Test
    void block_then_unblock() throws Exception {
        statusChange("block", "carte égarée").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));
        statusChange("unblock", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        assertThat(history()).containsExactly("null->ACTIVE", "ACTIVE->BLOCKED", "BLOCKED->ACTIVE");
        List<JsonNode> events = events();
        assertThat(events).hasSize(3);
        assertThat(events.get(1).get("status").asText()).isEqualTo("BLOCKED");
        assertThat(events.get(1).get("reason").asText()).isEqualTo("carte égarée");
        assertThat(events.get(2).get("status").asText()).isEqualTo("ACTIVE");
    }

    @Test
    void every_event_has_a_higher_sequence_equal_to_the_card_version() throws Exception {
        statusChange("block", null);
        changeLimits(100_000, 300_000).andExpect(status().isOk());
        statusChange("unblock", null);

        List<JsonNode> events = events();
        assertThat(events).hasSize(4);
        for (int i = 1; i < events.size(); i++) {
            assertThat(events.get(i).get("sequence").asLong())
                    .isGreaterThan(events.get(i - 1).get("sequence").asLong());
        }
        assertThat(events.get(3).get("sequence").asLong()).isEqualTo(cardVersion());
        // the last event carries the full state: the new limits too
        assertThat(events.get(3).get("dailyLimitMinor").asLong()).isEqualTo(100_000);
    }

    @Test
    void a_blocked_card_is_refused_at_once_by_the_card_check() throws Exception {
        statusChange("block", null).andExpect(status().isOk());
        mvc.perform(post("/internal/v1/cards/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("transactionId", UUID.randomUUID(), "pan", pan,
                                "expiry", expiry, "cvv", cvv, "amountMinor", 1_000))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("BLOCKED"));
    }

    @Test
    void opposition_is_final() throws Exception {
        statusChange("oppose", "carte volée").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPPOSED"));

        statusChange("unblock", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_STATUS_CHANGE_FORBIDDEN"));
        statusChange("block", null).andExpect(status().isConflict());
        assertThat(cardStatus()).isEqualTo("OPPOSED");
        assertThat(events()).hasSize(2);
    }

    @Test
    void a_blocked_card_can_be_opposed() throws Exception {
        statusChange("block", null);
        statusChange("oppose", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPPOSED"));
        assertThat(history()).containsExactly("null->ACTIVE", "ACTIVE->BLOCKED", "BLOCKED->OPPOSED");
    }

    @Test
    void the_same_change_twice_changes_nothing_the_second_time() throws Exception {
        statusChange("block", null).andExpect(status().isOk());
        statusChange("block", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));
        assertThat(history()).hasSize(2);
        assertThat(events()).hasSize(2);
    }

    @Test
    void unblocking_an_active_card_changes_nothing() throws Exception {
        statusChange("unblock", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(events()).hasSize(1);
    }

    @Test
    void a_status_change_on_an_unknown_card_gives_404() throws Exception {
        mvc.perform(post("/api/cards/{id}/block", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARD_NOT_FOUND"));
    }

    @Test
    void a_too_long_reason_gives_400() throws Exception {
        statusChange("block", "x".repeat(201)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(cardStatus()).isEqualTo("ACTIVE");
    }

    // ── limits ────────────────────────────────────────────────────────────────

    @Test
    void change_the_limits() throws Exception {
        changeLimits(300_000, 1_000_000).andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyLimitMinor").value(300_000))
                .andExpect(jsonPath("$.monthlyLimitMinor").value(1_000_000));

        mvc.perform(get("/api/cards/{id}/limits", cardId))
                .andExpect(jsonPath("$.dailyLimitMinor").value(300_000));
        JsonNode last = events().get(1);
        assertThat(last.get("dailyLimitMinor").asLong()).isEqualTo(300_000);
        assertThat(last.get("monthlyLimitMinor").asLong()).isEqualTo(1_000_000);
        assertThat(last.get("status").asText()).isEqualTo("ACTIVE");
    }

    @Test
    void a_zero_limit_is_allowed() throws Exception {
        changeLimits(0, 0).andExpect(status().isOk());
    }

    @Test
    void a_daily_limit_above_the_monthly_one_gives_400() throws Exception {
        changeLimits(2_000_000, 1_000_000).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMITS_INVALID"));
        assertThat(events()).hasSize(1);
    }

    @Test
    void a_limit_above_the_ceiling_gives_400() throws Exception {
        changeLimits(5_000_001, 20_000_000).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMIT_TOO_HIGH"));
        changeLimits(1_000_000, 20_000_001).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMIT_TOO_HIGH"));
        changeLimits(5_000_000, 20_000_000).andExpect(status().isOk());   // exactly the ceiling is fine
    }

    @Test
    void a_negative_or_missing_limit_gives_400() throws Exception {
        changeLimits(-1, 1_000).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(put("/api/cards/{id}/limits", cardId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyLimitMinor\": 1000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.monthlyLimitMinor").exists());
    }

    @Test
    void limits_of_an_unknown_card_give_404() throws Exception {
        mvc.perform(get("/api/cards/{id}/limits", UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(put("/api/cards/{id}/limits", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dailyLimitMinor\": 1000, \"monthlyLimitMinor\": 2000}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void a_card_without_a_limits_row_gets_the_defaults() throws Exception {
        jdbc.update("DELETE FROM card_limits WHERE card_id = ?::uuid", cardId);   // a card issued before CFL-72
        mvc.perform(get("/api/cards/{id}/limits", cardId))
                .andExpect(jsonPath("$.dailyLimitMinor").value(500_000));
        changeLimits(100_000, 200_000).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT daily_limit_cents FROM card_limits WHERE card_id = ?::uuid",
                Long.class, cardId)).isEqualTo(100_000L);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private ResultActions statusChange(String action, String reason) throws Exception {
        var request = post("/api/cards/{id}/" + action, cardId);
        if (reason != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", reason)));
        }
        return mvc.perform(request);
    }

    private ResultActions changeLimits(long daily, long monthly) throws Exception {
        return mvc.perform(put("/api/cards/{id}/limits", cardId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("dailyLimitMinor", daily, "monthlyLimitMinor", monthly))));
    }

    /** This card's events in the outbox, oldest first. */
    private List<JsonNode> events() {
        return jdbc.queryForList("""
                        SELECT payload::text FROM outbox_events
                        WHERE payload ->> 'cardId' = ? ORDER BY (payload ->> 'sequence')::bigint
                        """, String.class, cardId)
                .stream().map(this::parse).toList();
    }

    private List<String> history() {
        return jdbc.queryForList("""
                        SELECT coalesce(from_status, 'null') || '->' || to_status FROM card_status_history
                        WHERE card_id = ?::uuid ORDER BY created_at, (from_status IS NOT NULL)
                        """, String.class, cardId);
    }

    private long cardVersion() {
        return jdbc.queryForObject("SELECT version FROM cards WHERE id = ?::uuid", Long.class, cardId);
    }

    private String cardStatus() {
        return jdbc.queryForObject("SELECT status FROM cards WHERE id = ?::uuid", String.class, cardId);
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
