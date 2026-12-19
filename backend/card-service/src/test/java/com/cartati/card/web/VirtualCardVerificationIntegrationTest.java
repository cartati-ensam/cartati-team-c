package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.HashMap;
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

import com.cartati.card.domain.OperationStatus;
import com.cartati.card.domain.OperationType;
import com.cartati.card.messaging.CardOperationRecordedEvent;
import com.cartati.card.service.CardOperationService;
import com.cartati.card.service.VirtualCardExpiryJob;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The virtual-card rules of the card check (CFL-128): one explicit result per rule, in the contract's order,
 * singleUse in the answer, and the single use marked by card.operation.recorded.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class VirtualCardVerificationIntegrationTest {

    private static final String VERIFY = "/internal/v1/cards/verify";
    private static final String MERCHANT = "MERCHANT-42";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CardOperationService operations;
    @Autowired VirtualCardExpiryJob expiryJob;

    private String ownerId;
    private String parentId;
    private String parentPan;
    private String parentExpiry;

    @BeforeEach
    void issueAParentCard() throws Exception {
        ownerId = UUID.randomUUID().toString();
        String holder = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", ownerId, "firstName", "Amina",
                                "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String issued = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", json.readTree(holder).get("id").asText(),
                                "accountId", UUID.randomUUID().toString()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode body = json.readTree(issued);
        parentId = body.get("card").get("id").asText();
        parentPan = body.get("pan").asText();
        parentExpiry = mmYy(body.get("card"));
    }

    // ── each rule gives its own result ────────────────────────────────────────

    @Test
    void a_virtual_card_within_its_rules_is_ok_and_says_if_it_is_single_use() throws Exception {
        Virtual card = createVirtual(true, 100_000L, MERCHANT);

        verify(card, 100_000L, MERCHANT)                     // the maximum itself is allowed
                .andExpect(jsonPath("$.result").value("OK"))
                .andExpect(jsonPath("$.productType").value("VIRTUAL"))
                .andExpect(jsonPath("$.singleUse").value(true));

        Virtual multi = createVirtual(false, 100_000L, null);
        verify(multi, 50_000L, "ANY-SHOP")
                .andExpect(jsonPath("$.result").value("OK"))
                .andExpect(jsonPath("$.singleUse").value(false));
    }

    @Test
    void a_classic_card_has_no_single_use_field_and_no_virtual_rule() throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("transactionId", UUID.randomUUID().toString());
        request.put("pan", parentPan);
        request.put("expiry", parentExpiry);
        request.put("amountMinor", 400_000L);
        check(request)
                .andExpect(jsonPath("$.result").value("OK"))
                .andExpect(jsonPath("$.productType").value("CLASSIC"))
                .andExpect(jsonPath("$.singleUse").doesNotExist());
    }

    @Test
    void past_its_validity_gives_virtual_expired() throws Exception {
        Virtual card = createVirtual(false, 100_000L, null);
        jdbc.update("UPDATE virtual_cards SET valid_until = now() - interval '1 minute' WHERE card_id = ?::uuid",
                card.id);

        verify(card, 1_000L, null).andExpect(jsonPath("$.result").value("VIRTUAL_EXPIRED"));
    }

    @Test
    void once_closed_by_the_expiry_job_it_still_says_virtual_expired_not_closed() throws Exception {
        Virtual card = createVirtual(false, 100_000L, null);
        jdbc.update("UPDATE virtual_cards SET valid_until = now() - interval '1 minute' WHERE card_id = ?::uuid",
                card.id);
        expiryJob.run(Instant.now());
        assertThat(jdbc.queryForObject("SELECT status FROM cards WHERE id = ?::uuid", String.class, card.id))
                .isEqualTo("CLOSED");

        verify(card, 1_000L, null)
                .andExpect(jsonPath("$.result").value("VIRTUAL_EXPIRED"))
                .andExpect(jsonPath("$.status").value("CLOSED"));
    }

    @Test
    void a_single_use_card_already_used_gives_virtual_already_used() throws Exception {
        Virtual card = createVirtual(true, 100_000L, null);
        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("OK"));

        recordAuthorization(card.id, OperationStatus.AUTORISEE);

        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("VIRTUAL_ALREADY_USED"));
    }

    @Test
    void a_refused_payment_does_not_use_the_card() throws Exception {
        Virtual card = createVirtual(true, 100_000L, null);

        recordAuthorization(card.id, OperationStatus.REFUSEE);

        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("OK"));
        assertThat(usedAt(card.id)).isNull();
    }

    @Test
    void a_multi_use_card_keeps_paying_after_its_first_payment() throws Exception {
        Virtual card = createVirtual(false, 100_000L, null);

        recordAuthorization(card.id, OperationStatus.AUTORISEE);
        recordAuthorization(card.id, OperationStatus.AUTORISEE);

        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("OK"));
        assertThat(usedAt(card.id)).isNotNull();    // the first payment is remembered anyway
    }

    @Test
    void more_than_the_maximum_gives_virtual_amount_exceeded() throws Exception {
        Virtual card = createVirtual(false, 100_000L, null);

        verify(card, 100_001L, null).andExpect(jsonPath("$.result").value("VIRTUAL_AMOUNT_EXCEEDED"));
    }

    @Test
    void another_merchant_or_no_merchant_gives_virtual_wrong_merchant() throws Exception {
        Virtual card = createVirtual(false, 100_000L, MERCHANT);

        verify(card, 1_000L, "OTHER-SHOP").andExpect(jsonPath("$.result").value("VIRTUAL_WRONG_MERCHANT"));
        verify(card, 1_000L, null).andExpect(jsonPath("$.result").value("VIRTUAL_WRONG_MERCHANT"));
    }

    // ── order of the checks ───────────────────────────────────────────────────

    @Test
    void the_card_checks_come_before_the_virtual_rules() throws Exception {
        Virtual card = createVirtual(false, 100_000L, MERCHANT);
        Map<String, Object> request = request(card, 999_999L, "OTHER-SHOP");
        request.put("cvv", card.cvv.equals("000") ? "001" : "000");

        check(request).andExpect(jsonPath("$.result").value("CVV_MISMATCH"));
    }

    @Test
    void the_virtual_rules_are_checked_in_the_contract_order() throws Exception {
        Virtual card = createVirtual(true, 100_000L, MERCHANT);
        recordAuthorization(card.id, OperationStatus.AUTORISEE);

        // used + too much + wrong merchant: "already used" wins
        verify(card, 999_999L, "OTHER-SHOP").andExpect(jsonPath("$.result").value("VIRTUAL_ALREADY_USED"));

        Virtual fresh = createVirtual(false, 100_000L, MERCHANT);
        // too much + wrong merchant: "amount exceeded" wins
        verify(fresh, 999_999L, "OTHER-SHOP").andExpect(jsonPath("$.result").value("VIRTUAL_AMOUNT_EXCEEDED"));

        jdbc.update("UPDATE virtual_cards SET valid_until = now() - interval '1 minute' WHERE card_id = ?::uuid",
                card.id);
        // expired + used + too much + wrong merchant: "expired" wins
        verify(card, 999_999L, "OTHER-SHOP").andExpect(jsonPath("$.result").value("VIRTUAL_EXPIRED"));
    }

    @Test
    void the_check_stays_read_only() throws Exception {
        Virtual card = createVirtual(true, 100_000L, null);

        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("OK"));
        verify(card, 10_000L, null).andExpect(jsonPath("$.result").value("OK"));

        assertThat(usedAt(card.id)).isNull();   // only the accepted payment's event marks it used
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private record Virtual(String id, String pan, String cvv, String expiry) {
    }

    private Virtual createVirtual(boolean singleUse, long maxAmountMinor, String merchantId) throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("parentCardId", parentId);
        request.put("singleUse", singleUse);
        request.put("validityHours", 2);
        request.put("maxAmountMinor", maxAmountMinor);
        if (merchantId != null) {
            request.put("merchantId", merchantId);
        }
        String body = mvc.perform(post("/api/cards/virtual").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("X-User-Id", ownerId)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode created = json.readTree(body);
        return new Virtual(created.get("card").get("id").asText(), created.get("pan").asText(),
                created.get("cvv").asText(), mmYy(created.get("card")));
    }

    private Map<String, Object> request(Virtual card, long amountMinor, String merchantId) {
        Map<String, Object> request = new HashMap<>();
        request.put("transactionId", UUID.randomUUID().toString());
        request.put("pan", card.pan);
        request.put("expiry", card.expiry);
        request.put("cvv", card.cvv);
        request.put("channel", "ECOMMERCE");
        request.put("amountMinor", amountMinor);
        if (merchantId != null) {
            request.put("merchantId", merchantId);
        }
        return request;
    }

    private ResultActions verify(Virtual card, long amountMinor, String merchantId) throws Exception {
        return check(request(card, amountMinor, merchantId));
    }

    private ResultActions check(Map<String, Object> request) throws Exception {
        return mvc.perform(post(VERIFY)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                .andExpect(status().isOk());
    }

    private void recordAuthorization(String cardId, OperationStatus status) {
        UUID transactionId = UUID.randomUUID();
        operations.record(new CardOperationRecordedEvent(UUID.randomUUID(), CardOperationRecordedEvent.TYPE, "1.0",
                Instant.now(), transactionId, transactionId, OperationType.AUTHORIZATION, UUID.fromString(cardId),
                status, status == OperationStatus.REFUSEE ? "SOLDE_INSUFFISANT" : null, 10_000L, "MAD",
                "MERCHANT-42", null));
    }

    private Object usedAt(String cardId) {
        return jdbc.queryForObject("SELECT used_at FROM virtual_cards WHERE card_id = ?::uuid", Object.class, cardId);
    }

    private static String mmYy(JsonNode card) {
        return String.format("%02d/%02d", card.get("expiryMonth").asInt(), card.get("expiryYear").asInt() % 100);
    }
}
