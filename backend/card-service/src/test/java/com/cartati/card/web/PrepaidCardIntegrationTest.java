package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.card.service.Luhn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Prepaid cards and the new issuance options (CFL-120): product type, identification level, maximum balance
 * in card.status.changed (what issuer-service needs to accept a top-up), starting limits, and no PAN or CVV
 * for an AGENT or ADMIN. RabbitMQ is off: the events stay in outbox_events, where we read them.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class PrepaidCardIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private String ownerId;
    private String holderId;

    @BeforeEach
    void createAHolder() throws Exception {
        ownerId = UUID.randomUUID().toString();
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", ownerId, "firstName", "Amina",
                                "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        holderId = json.readTree(holder).get("id").asText();
    }

    // ── prepaid card ──────────────────────────────────────────────────────────

    @Test
    void an_anonymous_prepaid_card_gets_its_bin_its_ceiling_and_an_event_with_max_balance() throws Exception {
        String accountId = UUID.randomUUID().toString();
        JsonNode body = body(issue(request(accountId, "PREPAID", "ANONYMOUS"), null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.card.productType").value("PREPAID"))
                .andExpect(jsonPath("$.card.accountId").value(accountId)));
        String cardId = body.get("card").get("id").asText();
        String pan = body.get("pan").asText();

        assertThat(pan).startsWith("497011").hasSize(16);
        assertThat(Luhn.isValid(pan)).isTrue();
        assertThat(jdbc.queryForMap("SELECT kyc_level, max_balance_cents FROM prepaid_cards WHERE card_id = ?::uuid",
                cardId)).containsEntry("kyc_level", "ANONYMOUS").containsEntry("max_balance_cents", 200_000L);

        List<JsonNode> events = events(cardId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("productType").asText()).isEqualTo("PREPAID");
        assertThat(events.get(0).get("maxBalanceMinor").asLong()).isEqualTo(200_000);
        assertThat(events.get(0).get("accountId").asText()).isEqualTo(accountId);
        assertThat(events.get(0).toString()).doesNotContain(pan);
    }

    @Test
    void a_verified_holder_gets_the_higher_ceiling() throws Exception {
        String cardId = body(issue(request(UUID.randomUUID().toString(), "PREPAID", "VERIFIED"), null)
                .andExpect(status().isCreated())).get("card").get("id").asText();

        assertThat(events(cardId).get(0).get("maxBalanceMinor").asLong()).isEqualTo(2_000_000);
    }

    @Test
    void every_later_event_of_a_prepaid_card_keeps_its_max_balance() throws Exception {
        String cardId = body(issue(request(UUID.randomUUID().toString(), "PREPAID", "ANONYMOUS"), null)
                .andExpect(status().isCreated())).get("card").get("id").asText();

        mvc.perform(post("/api/cards/{id}/block", cardId).header("X-User-Id", ownerId)).andExpect(status().isOk());
        mvc.perform(put("/api/cards/{id}/limits", cardId).header("X-User-Id", ownerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("dailyLimitMinor", 100_000,
                                "monthlyLimitMinor", 300_000))))
                .andExpect(status().isOk());

        List<JsonNode> events = events(cardId);
        assertThat(events).hasSize(3);
        events.forEach(event -> assertThat(event.get("maxBalanceMinor").asLong()).isEqualTo(200_000));
    }

    @Test
    void a_classic_card_stays_on_497010_without_max_balance() throws Exception {
        JsonNode body = body(issue(request(UUID.randomUUID().toString(), null, null), null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.card.productType").value("CLASSIC")));
        String cardId = body.get("card").get("id").asText();

        assertThat(body.get("pan").asText()).startsWith("497010");
        assertThat(events(cardId).get(0).has("maxBalanceMinor")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM prepaid_cards WHERE card_id = ?::uuid",
                Integer.class, cardId)).isZero();
    }

    // ── refused requests: nothing is created ──────────────────────────────────

    @Test
    void a_prepaid_card_without_kyc_level_gives_400() throws Exception {
        issue(request(UUID.randomUUID().toString(), "PREPAID", null), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(cardsOfHolder()).isZero();
    }

    @Test
    void a_kyc_level_on_a_classic_card_or_a_virtual_card_here_gives_400() throws Exception {
        issue(request(UUID.randomUUID().toString(), "CLASSIC", "VERIFIED"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        issue(request(UUID.randomUUID().toString(), "VIRTUAL", null), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(cardsOfHolder()).isZero();
    }

    // ── starting limits ───────────────────────────────────────────────────────

    @Test
    void the_starting_limits_asked_are_used_and_sent() throws Exception {
        Map<String, Object> request = request(UUID.randomUUID().toString(), "PREPAID", "VERIFIED");
        request.put("dailyLimitMinor", 50_000L);
        request.put("monthlyLimitMinor", 150_000L);
        String cardId = body(issue(request, null).andExpect(status().isCreated())).get("card").get("id").asText();

        JsonNode event = events(cardId).get(0);
        assertThat(event.get("dailyLimitMinor").asLong()).isEqualTo(50_000);
        assertThat(event.get("monthlyLimitMinor").asLong()).isEqualTo(150_000);
    }

    @Test
    void starting_limits_out_of_bounds_or_daily_above_monthly_give_400() throws Exception {
        Map<String, Object> tooLow = request(UUID.randomUUID().toString(), null, null);
        tooLow.put("dailyLimitMinor", 9_999L);                       // floor 10 000
        issue(tooLow, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        Map<String, Object> tooHigh = request(UUID.randomUUID().toString(), null, null);
        tooHigh.put("monthlyLimitMinor", 20_000_001L);               // ceiling 20 000 000
        issue(tooHigh, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        Map<String, Object> inverted = request(UUID.randomUUID().toString(), null, null);
        inverted.put("dailyLimitMinor", 300_000L);
        inverted.put("monthlyLimitMinor", 200_000L);
        issue(inverted, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LIMITS_INVALID"));

        assertThat(cardsOfHolder()).isZero();
    }

    // ── the agent never sees the number or the CVV ────────────────────────────

    @Test
    void an_agent_or_an_admin_gets_the_masked_card_only() throws Exception {
        for (String role : List.of("AGENT", "ADMIN")) {
            issue(request(UUID.randomUUID().toString(), "PREPAID", "ANONYMOUS"), role)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.card.maskedPan").exists())
                    .andExpect(jsonPath("$.pan").doesNotExist())
                    .andExpect(jsonPath("$.cvv").doesNotExist());
        }
        assertThat(cardsOfHolder()).isEqualTo(2);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private Map<String, Object> request(String accountId, String productType, String kycLevel) {
        Map<String, Object> request = new HashMap<>();
        request.put("holderId", holderId);
        request.put("accountId", accountId);
        if (productType != null) {
            request.put("productType", productType);
        }
        if (kycLevel != null) {
            request.put("kycLevel", kycLevel);
        }
        return request;
    }

    private ResultActions issue(Map<String, Object> request, String roles) throws Exception {
        MockHttpServletRequestBuilder call = post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(request));
        if (roles != null) {
            call.header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", roles);
        }
        return mvc.perform(call);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private int cardsOfHolder() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM cards WHERE holder_id = ?::uuid",
                Integer.class, holderId);
        return count == null ? 0 : count;
    }

    private List<JsonNode> events(String cardId) {
        return jdbc.queryForList("""
                        SELECT payload::text FROM outbox_events
                        WHERE payload ->> 'cardId' = ? ORDER BY (payload ->> 'sequence')::bigint
                        """, String.class, cardId)
                .stream().map(this::parse).toList();
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
