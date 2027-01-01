package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
import com.cartati.card.service.VirtualCardExpiryJob;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Temporary virtual cards (CFL-126): the 3 rules stored at creation, the Idempotency-Key, who may create one,
 * and the automatic expiry. RabbitMQ is off: the events stay in outbox_events, where we read them.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class VirtualCardIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired VirtualCardExpiryJob expiryJob;

    private String ownerId;
    private String holderId;
    private String parentId;
    private String accountId;

    @BeforeEach
    void issueAParentCard() throws Exception {
        ownerId = UUID.randomUUID().toString();
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", ownerId, "firstName", "Amina",
                                "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        holderId = json.readTree(holder).get("id").asText();
        accountId = UUID.randomUUID().toString();
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holderId, "accountId", accountId))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        parentId = json.readTree(issued).get("card").get("id").asText();
    }

    // ── creation: the 3 rules ─────────────────────────────────────────────────

    @Test
    void the_card_and_its_three_rules_are_stored_at_creation() throws Exception {
        Instant before = Instant.now();
        String body = create(request(true, 3, 150_000L, "MERCHANT-42"), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.card.productType").value("VIRTUAL"))
                .andExpect(jsonPath("$.card.status").value("ACTIVE"))
                .andExpect(jsonPath("$.card.holderId").value(holderId))
                .andExpect(jsonPath("$.card.accountId").value(accountId))
                .andExpect(jsonPath("$.rules.parentCardId").value(parentId))
                .andExpect(jsonPath("$.rules.singleUse").value(true))
                .andExpect(jsonPath("$.rules.maxAmountMinor").value(150_000))
                .andExpect(jsonPath("$.rules.merchantId").value("MERCHANT-42"))
                .andReturn().getResponse().getContentAsString();
        JsonNode created = json.readTree(body);
        String cardId = created.get("card").get("id").asText();
        String pan = created.get("pan").asText();

        // its own BIN, a valid Luhn number, a 3-digit CVV, masked everywhere else
        assertThat(pan).startsWith("497012").hasSize(16);
        assertThat(Luhn.isValid(pan)).isTrue();
        assertThat(created.get("cvv").asText()).matches("[0-9]{3}");
        assertThat(created.get("card").get("maskedPan").asText()).isEqualTo("497012******" + pan.substring(12));

        // the 3 rules in virtual_cards
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM virtual_cards WHERE card_id = ?::uuid", cardId);
        assertThat(row.get("parent_card_id").toString()).isEqualTo(parentId);
        assertThat(row.get("single_use")).isEqualTo(true);
        assertThat(row.get("max_amount_cents")).isEqualTo(150_000L);
        assertThat(row.get("merchant_id")).isEqualTo("MERCHANT-42");
        Instant validUntil = ((java.sql.Timestamp) row.get("valid_until")).toInstant();
        assertThat(validUntil).isBetween(before.plus(Duration.ofHours(3)), Instant.now().plus(Duration.ofHours(3)));

        // the card's expiry is the month of valid_until, so the card check compares the right month
        YearMonth expiry = YearMonth.from(validUntil.atZone(ZoneOffset.UTC));
        assertThat(created.get("card").get("expiryMonth").asInt()).isEqualTo(expiry.getMonthValue());
        assertThat(created.get("card").get("expiryYear").asInt()).isEqualTo(expiry.getYear());

        // limits = the maximum amount, so issuer-service refuses more with PLAFOND_DEPASSE
        assertThat(jdbc.queryForMap("SELECT daily_limit_cents, monthly_limit_cents FROM card_limits "
                + "WHERE card_id = ?::uuid", cardId)).containsValues(150_000L, 150_000L);

        // the holder who created it is the actor of the first history row
        assertThat(jdbc.queryForObject("SELECT actor FROM card_status_history WHERE card_id = ?::uuid",
                String.class, cardId)).isEqualTo(ownerId);

        // card.status.changed reaches issuer-service: VIRTUAL, ACTIVE, its limits, never the number
        List<JsonNode> events = events(cardId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("productType").asText()).isEqualTo("VIRTUAL");
        assertThat(events.get(0).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(events.get(0).get("accountId").asText()).isEqualTo(accountId);
        assertThat(events.get(0).get("dailyLimitMinor").asLong()).isEqualTo(150_000);
        assertThat(events.get(0).toString()).doesNotContain(pan);
    }

    @Test
    void without_a_merchant_the_card_works_everywhere() throws Exception {
        String body = create(request(false, 24, 10_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rules.singleUse").value(false))
                .andExpect(jsonPath("$.rules.merchantId").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(body).get("card").get("id").asText();
        assertThat(jdbc.queryForObject("SELECT merchant_id FROM virtual_cards WHERE card_id = ?::uuid",
                String.class, cardId)).isNull();
    }

    @Test
    void the_card_list_and_the_card_give_the_rules_of_a_virtual_card_only() throws Exception {
        String body = create(request(true, 3, 150_000L, "MERCHANT-42"), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(body).get("card").get("id").asText();

        mvc.perform(get("/api/cardholders/" + holderId + "/cards").header("X-User-Id", ownerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(cardId))
                .andExpect(jsonPath("$[0].maxAmountMinor").value(150_000))
                .andExpect(jsonPath("$[0].singleUse").value(true))
                .andExpect(jsonPath("$[0].used").value(false))
                .andExpect(jsonPath("$[0].merchantId").value("MERCHANT-42"))
                .andExpect(jsonPath("$[0].validUntil").exists())
                .andExpect(jsonPath("$[1].id").value(parentId))
                .andExpect(jsonPath("$[1].maxAmountMinor").doesNotExist())
                .andExpect(jsonPath("$[1].validUntil").doesNotExist());
        mvc.perform(get("/api/cards/" + cardId).header("X-User-Id", ownerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxAmountMinor").value(150_000));
        // still there after an action on the card
        mvc.perform(post("/api/cards/" + cardId + "/block").header("X-User-Id", ownerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"))
                .andExpect(jsonPath("$.maxAmountMinor").value(150_000));
    }

    @Test
    void the_refusal_above_the_daily_limit_is_written_in_MAD() throws Exception {
        jdbc.update("UPDATE card_limits SET daily_limit_cents = 10000 WHERE card_id = ?::uuid", parentId);
        create(request(true, 3, 20_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                        "Montant maximum au-dessus du plafond journalier de la carte (100,00 MAD)"));
    }

    // ── Idempotency-Key ───────────────────────────────────────────────────────

    @Test
    void a_double_tap_with_the_same_key_gives_the_same_card_once() throws Exception {
        String key = UUID.randomUUID().toString();
        Map<String, Object> request = request(true, 2, 50_000L, null);
        String first = create(request, key, ownerId, null).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(first).get("card").get("id").asText();

        create(request, key, ownerId, null)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.card.id").value(cardId))
                .andExpect(jsonPath("$.rules.maxAmountMinor").value(50_000))
                .andExpect(jsonPath("$.pan").doesNotExist())     // shown once, never again
                .andExpect(jsonPath("$.cvv").doesNotExist());

        assertThat(virtualCardsOfParent()).isEqualTo(1);
        assertThat(events(cardId)).hasSize(1);
    }

    @Test
    void two_simultaneous_requests_with_the_same_key_create_one_card() throws Exception {
        String key = UUID.randomUUID().toString();
        Map<String, Object> request = request(true, 2, 50_000L, null);
        Callable<Integer> call = () -> create(request, key, ownerId, null).andReturn().getResponse().getStatus();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> answers = pool.invokeAll(List.of(call, call));
            List<Integer> statuses = List.of(answers.get(0).get(), answers.get(1).get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 200);
        } finally {
            pool.shutdown();
        }
        assertThat(virtualCardsOfParent()).isEqualTo(1);
    }

    @Test
    void the_same_key_with_another_request_gives_409() throws Exception {
        String key = UUID.randomUUID().toString();
        create(request(true, 2, 50_000L, null), key, ownerId, null).andExpect(status().isCreated());

        create(request(true, 2, 60_000L, null), key, ownerId, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(virtualCardsOfParent()).isEqualTo(1);
    }

    @Test
    void without_a_valid_idempotency_key_the_answer_is_400() throws Exception {
        create(request(true, 2, 50_000L, null), null, ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        create(request(true, 2, 50_000L, null), "not-a-uuid", ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(virtualCardsOfParent()).isZero();
    }

    // ── refused requests: nothing is created ──────────────────────────────────

    @Test
    void a_validity_outside_1_to_24_hours_gives_400() throws Exception {
        create(request(true, 25, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        create(request(true, 0, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(virtualCardsOfParent()).isZero();
    }

    @Test
    void an_amount_of_zero_or_above_the_parent_daily_limit_gives_400() throws Exception {
        create(request(true, 2, 0L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        create(request(true, 2, 500_001L, null), UUID.randomUUID().toString(), ownerId, null)  // daily = 500 000
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(virtualCardsOfParent()).isZero();
    }

    @Test
    void a_bad_merchant_id_gives_400() throws Exception {
        create(request(true, 2, 50_000L, "a b<script>"), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void a_blocked_parent_card_gives_409() throws Exception {
        mvc.perform(post("/api/cards/{id}/block", parentId).header("X-User-Id", ownerId))
                .andExpect(status().isOk());

        create(request(true, 2, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_NOT_ACTIVE"));
        assertThat(virtualCardsOfParent()).isZero();
    }

    @Test
    void a_virtual_card_cannot_create_another_one() throws Exception {
        String body = create(request(false, 2, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Map<String, Object> fromVirtual = request(false, 2, 10_000L, null);
        fromVirtual.put("parentCardId", json.readTree(body).get("card").get("id").asText());

        create(fromVirtual, UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    // ── who may create one ────────────────────────────────────────────────────

    @Test
    void someone_else_gets_403_and_nothing_is_created() throws Exception {
        create(request(true, 2, 50_000L, null), UUID.randomUUID().toString(), UUID.randomUUID().toString(), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(virtualCardsOfParent()).isZero();
    }

    @Test
    void an_agent_may_create_one_for_a_client() throws Exception {
        String agentId = UUID.randomUUID().toString();
        String body = create(request(true, 2, 50_000L, null), UUID.randomUUID().toString(), agentId, "AGENT")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.card.holderId").value(holderId))
                .andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(body).get("card").get("id").asText();
        assertThat(jdbc.queryForObject("SELECT actor FROM card_status_history WHERE card_id = ?::uuid",
                String.class, cardId)).isEqualTo(agentId);
    }

    @Test
    void without_x_user_id_401_and_an_unknown_parent_404() throws Exception {
        create(request(true, 2, 50_000L, null), UUID.randomUUID().toString(), null, null)
                .andExpect(status().isUnauthorized());

        Map<String, Object> unknown = request(true, 2, 50_000L, null);
        unknown.put("parentCardId", UUID.randomUUID().toString());
        create(unknown, UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isNotFound());
    }

    // ── automatic expiry ──────────────────────────────────────────────────────

    @Test
    void the_card_is_closed_automatically_when_its_validity_is_over() throws Exception {
        String body = create(request(false, 2, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(body).get("card").get("id").asText();
        Instant now = Instant.now();

        expiryJob.run(now.plus(Duration.ofHours(1)));      // still valid
        assertThat(cardStatus(cardId)).isEqualTo("ACTIVE");

        expiryJob.run(now.plus(Duration.ofHours(2)).plusSeconds(5));   // validity over
        assertThat(cardStatus(cardId)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForList("""
                        SELECT coalesce(from_status, 'null') || '->' || to_status || ' by ' || actor
                        FROM card_status_history WHERE card_id = ?::uuid ORDER BY created_at, (from_status IS NOT NULL)
                        """, String.class, cardId))
                .containsExactly("null->ACTIVE by " + ownerId, "ACTIVE->CLOSED by SYSTEM");

        List<JsonNode> events = events(cardId);
        assertThat(events).hasSize(2);
        assertThat(events.get(1).get("status").asText()).isEqualTo("CLOSED");
        assertThat(events.get(1).get("reason").asText()).isNotBlank();
        assertThat(events.get(1).get("sequence").asLong())
                .isEqualTo(jdbc.queryForObject("SELECT version FROM cards WHERE id = ?::uuid", Long.class, cardId));

        // a second run changes nothing: no new history row, no new event
        expiryJob.run(now.plus(Duration.ofHours(3)));
        assertThat(events(cardId)).hasSize(2);
    }

    @Test
    void an_opposed_virtual_card_stays_opposed_and_the_parent_is_never_touched() throws Exception {
        String body = create(request(false, 1, 50_000L, null), UUID.randomUUID().toString(), ownerId, null)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String cardId = json.readTree(body).get("card").get("id").asText();
        mvc.perform(post("/api/cards/{id}/oppose", cardId).header("X-User-Id", ownerId))
                .andExpect(status().isOk());

        expiryJob.run(Instant.now().plus(Duration.ofHours(2)));

        assertThat(cardStatus(cardId)).isEqualTo("OPPOSED");
        assertThat(cardStatus(parentId)).isEqualTo("ACTIVE");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private Map<String, Object> request(boolean singleUse, int validityHours, long maxAmountMinor, String merchantId) {
        Map<String, Object> request = new HashMap<>();
        request.put("parentCardId", parentId);
        request.put("singleUse", singleUse);
        request.put("validityHours", validityHours);
        request.put("maxAmountMinor", maxAmountMinor);
        if (merchantId != null) {
            request.put("merchantId", merchantId);
        }
        return request;
    }

    private ResultActions create(Map<String, Object> request, String key, String userId, String roles)
            throws Exception {
        MockHttpServletRequestBuilder call = post("/api/cards/virtual").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(request));
        if (key != null) {
            call.header("Idempotency-Key", key);
        }
        if (userId != null) {
            call.header("X-User-Id", userId);
        }
        if (roles != null) {
            call.header("X-User-Roles", roles);
        }
        return mvc.perform(call);
    }

    private int virtualCardsOfParent() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM virtual_cards WHERE parent_card_id = ?::uuid",
                Integer.class, parentId);
        return count == null ? 0 : count;
    }

    private String cardStatus(String cardId) {
        return jdbc.queryForObject("SELECT status FROM cards WHERE id = ?::uuid", String.class, cardId);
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
