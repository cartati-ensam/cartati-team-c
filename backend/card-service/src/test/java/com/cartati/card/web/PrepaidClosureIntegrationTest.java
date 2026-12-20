package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.card.exception.PrepaidClosureRefusedException;
import com.cartati.card.service.IssuerAccounts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Closing a prepaid card with its balance paid out (CFL-123). issuer-service is replaced by a mock: these tests
 * check card-service's side of the contract issuer-service.provides-to.card-service. The bank first, the card after:
 * when the bank refuses or does not answer, the card stays usable. RabbitMQ is off: events are read in outbox_events.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class PrepaidClosureIntegrationTest {

    private static final Instant CLOSED_AT = Instant.parse("2026-12-20T16:00:00Z");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockBean IssuerAccounts issuer;

    private String ownerId;
    private String holderId;
    private final String agentId = UUID.randomUUID().toString();

    @BeforeEach
    void createAHolder() throws Exception {
        ownerId = UUID.randomUUID().toString();
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", ownerId, "firstName", "Amina",
                                "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        holderId = json.readTree(holder).get("id").asText();
    }

    // ── closed, balance paid out ──────────────────────────────────────────────

    @Test
    void an_agent_closes_a_prepaid_card_and_the_balance_is_paid_in_cash() throws Exception {
        Issued card = issue("PREPAID");
        when(issuer.closeAccount(card.accountId(), card.uuid(), null))
                .thenReturn(new IssuerAccounts.Payout(card.accountId(), 12_345, "CASH", null, CLOSED_AT));

        close(card.id(), null, "AGENT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.card.status").value("CLOSED"))
                .andExpect(jsonPath("$.card.pan").doesNotExist())
                .andExpect(jsonPath("$.paidOutMinor").value(12_345))
                .andExpect(jsonPath("$.payout").value("CASH"))
                .andExpect(jsonPath("$.targetAccountId").doesNotExist());

        assertThat(cardStatus(card.id())).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT closed_at FROM prepaid_cards WHERE card_id = ?::uuid",
                java.sql.Timestamp.class, card.id())).isNotNull();
        assertThat(jdbc.queryForMap("""
                SELECT from_status, to_status, actor FROM card_status_history
                WHERE card_id = ?::uuid ORDER BY created_at DESC LIMIT 1""", card.id()))
                .containsEntry("from_status", "ACTIVE").containsEntry("to_status", "CLOSED")
                .containsEntry("actor", agentId);
        List<JsonNode> events = events(card.id());
        assertThat(events).hasSize(2);   // issuance, then closing
        assertThat(events.get(1).get("status").asText()).isEqualTo("CLOSED");
        assertThat(events.get(1).toString()).doesNotContain(card.pan());
    }

    @Test
    void the_balance_can_go_to_a_current_account_of_the_holder() throws Exception {
        Issued card = issue("PREPAID");
        UUID current = UUID.randomUUID();
        when(issuer.closeAccount(card.accountId(), card.uuid(), current))
                .thenReturn(new IssuerAccounts.Payout(card.accountId(), 5_000, "TRANSFER", current, CLOSED_AT));

        close(card.id(), current, "ADMIN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payout").value("TRANSFER"))
                .andExpect(jsonPath("$.targetAccountId").value(current.toString()));
    }

    @Test
    void a_closed_card_can_no_longer_pay() throws Exception {
        Issued card = issue("PREPAID");
        when(issuer.closeAccount(any(), any(), isNull()))
                .thenReturn(new IssuerAccounts.Payout(card.accountId(), 0, "CASH", null, CLOSED_AT));
        close(card.id(), null, "AGENT").andExpect(status().isOk());

        Map<String, Object> check = new HashMap<>();
        check.put("transactionId", UUID.randomUUID());
        check.put("pan", card.pan());
        check.put("expiry", card.expiry());
        check.put("cvv", card.cvv());
        check.put("amountMinor", 1_000);
        mvc.perform(post("/internal/v1/cards/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(check)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("CLOSED"));
    }

    @Test
    void the_virtual_cards_made_from_it_are_closed_too() throws Exception {
        Issued card = issue("PREPAID");
        String virtualId = createVirtual(card.id());
        when(issuer.closeAccount(any(), any(), isNull()))
                .thenReturn(new IssuerAccounts.Payout(card.accountId(), 0, "CASH", null, CLOSED_AT));

        close(card.id(), null, "AGENT").andExpect(status().isOk());

        assertThat(cardStatus(virtualId)).isEqualTo("CLOSED");
        List<JsonNode> virtualEvents = events(virtualId);
        assertThat(virtualEvents.get(virtualEvents.size() - 1).get("status").asText()).isEqualTo("CLOSED");
    }

    @Test
    void closing_again_gives_the_same_payout_and_no_second_event() throws Exception {
        Issued card = issue("PREPAID");
        IssuerAccounts.Payout payout = new IssuerAccounts.Payout(card.accountId(), 7_000, "CASH", null, CLOSED_AT);
        when(issuer.closeAccount(card.accountId(), card.uuid(), null)).thenReturn(payout);

        close(card.id(), null, "AGENT").andExpect(status().isOk());
        close(card.id(), null, "AGENT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.card.status").value("CLOSED"))
                .andExpect(jsonPath("$.paidOutMinor").value(7_000));

        assertThat(events(card.id())).hasSize(2);
        verify(issuer, times(2)).closeAccount(card.accountId(), card.uuid(), null);
    }

    // ── the bank refuses or does not answer: the card stays usable ────────────

    @Test
    void a_payment_not_captured_yet_gives_409_hold_pending_and_the_card_stays_active() throws Exception {
        Issued card = issue("PREPAID");
        when(issuer.closeAccount(any(), any(), any())).thenThrow(PrepaidClosureRefusedException.holdPending());

        close(card.id(), null, "AGENT")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOLD_PENDING"));

        assertNothingClosed(card);
    }

    @Test
    void no_answer_from_the_bank_gives_503_and_the_card_stays_active() throws Exception {
        Issued card = issue("PREPAID");
        when(issuer.closeAccount(any(), any(), any())).thenThrow(PrepaidClosureRefusedException.issuerUnavailable());

        close(card.id(), null, "AGENT")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ISSUER_UNAVAILABLE"));

        assertNothingClosed(card);
    }

    // ── refused before calling the bank ───────────────────────────────────────

    @Test
    void a_classic_card_gives_422_card_not_prepaid() throws Exception {
        Issued card = issue("CLASSIC");

        close(card.id(), null, "AGENT")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NOT_PREPAID"));

        verifyNoInteractions(issuer);
        assertThat(cardStatus(card.id())).isEqualTo("ACTIVE");
    }

    @Test
    void the_holder_cannot_close_it_alone_403() throws Exception {
        Issued card = issue("PREPAID");

        mvc.perform(post("/api/cards/{id}/close", card.id()).header("X-User-Id", ownerId))
                .andExpect(status().isForbidden());

        verifyNoInteractions(issuer);
        assertNothingClosed(card);
    }

    @Test
    void the_card_s_own_account_as_target_gives_400() throws Exception {
        Issued card = issue("PREPAID");

        close(card.id(), card.accountId(), "AGENT")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        verifyNoInteractions(issuer);
    }

    @Test
    void an_unknown_card_gives_404() throws Exception {
        close(UUID.randomUUID().toString(), null, "AGENT").andExpect(status().isNotFound());
        verifyNoInteractions(issuer);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /** A card issued by its holder: the only answer with the number and CVV. toString hides them. */
    private record Issued(String id, UUID accountId, String pan, String cvv, String expiry) {
        UUID uuid() {
            return UUID.fromString(id);
        }

        @Override
        public String toString() {
            return "Issued[id=" + id + "]";
        }
    }

    private Issued issue(String productType) throws Exception {
        UUID accountId = UUID.randomUUID();
        Map<String, Object> request = new HashMap<>();
        request.put("holderId", holderId);
        request.put("accountId", accountId);
        request.put("productType", productType);
        if ("PREPAID".equals(productType)) {
            request.put("kycLevel", "ANONYMOUS");
        }
        JsonNode body = json.readTree(mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        JsonNode card = body.get("card");
        String expiry = String.format("%02d/%02d", card.get("expiryMonth").asInt(), card.get("expiryYear").asInt() % 100);
        return new Issued(card.get("id").asText(), accountId, body.get("pan").asText(), body.get("cvv").asText(), expiry);
    }

    private String createVirtual(String parentId) throws Exception {
        String body = mvc.perform(post("/api/cards/virtual").header("X-User-Id", ownerId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("parentCardId", parentId, "singleUse", false,
                                "validityHours", 2, "maxAmountMinor", 10_000))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("card").get("id").asText();
    }

    private ResultActions close(String cardId, UUID targetAccountId, String role) throws Exception {
        MockHttpServletRequestBuilder call = post("/api/cards/{id}/close", cardId)
                .header("X-User-Id", agentId).header("X-User-Roles", role);
        if (targetAccountId != null) {
            call.contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("targetAccountId", targetAccountId)));
        }
        return mvc.perform(call);
    }

    private void assertNothingClosed(Issued card) {
        assertThat(cardStatus(card.id())).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT closed_at FROM prepaid_cards WHERE card_id = ?::uuid",
                java.sql.Timestamp.class, card.id())).isNull();
        assertThat(events(card.id())).hasSize(1);   // the issuance only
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
