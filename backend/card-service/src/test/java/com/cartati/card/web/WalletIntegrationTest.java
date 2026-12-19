package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.card.exception.WalletRefusedException;
import com.cartati.card.service.TokenVault;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The mobile wallet (CFL-133): card-service decrypts the number, asks the token vault for a token (mocked here; the
 * real HTTP call is tested in FraudTokenClientTest) and keeps only the token reference.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class WalletIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String DEVICE_ID = "dGhpcy1pcy1hLXJhbmRvbS1kZXZpY2UtaWQtMDEyMzQ1Njc4OQ";
    private static final Instant EXPIRES = Instant.parse("2027-12-19T10:00:00Z");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockBean TokenVault vault;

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
        when(vault.create(any(), anyString(), anyString()))
                .thenAnswer(call -> new TokenVault.CreatedToken("tok-" + UUID.randomUUID(), EXPIRES));
    }

    @Test
    void the_holder_adds_a_card_and_only_the_token_reference_is_kept() throws Exception {
        JsonNode issued = issueCard();
        String cardId = issued.get("card").get("id").asText();
        String pan = issued.get("pan").asText();

        JsonNode body = body(add(cardId, ownerId, DEVICE_ID)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.cardId").value(cardId))
                .andExpect(jsonPath("$.expiresAt").value("2027-12-19T10:00:00Z")));
        String token = body.get("token").asText();

        assertThat(body.toString()).doesNotContain(pan).doesNotContain(DEVICE_ID);
        assertThat(body.get("maskedPan").asText()).endsWith(pan.substring(12));
        verify(vault).create(UUID.fromString(cardId), pan, DEVICE_ID);    // the real number goes to the vault only
        assertThat(jdbc.queryForObject("SELECT token_ref FROM wallet_provisions WHERE card_id = ?::uuid AND status = 'ACTIVE'",
                String.class, cardId)).isEqualTo(token);
    }

    @Test
    void adding_it_again_from_a_new_phone_revokes_the_old_token() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        String first = body(add(cardId, ownerId, DEVICE_ID).andExpect(status().isCreated())).get("token").asText();
        String second = body(add(cardId, ownerId, DEVICE_ID.replace('d', 'e')).andExpect(status().isCreated()))
                .get("token").asText();

        verify(vault).revokeQuietly(first);
        assertThat(jdbc.queryForList("SELECT token_ref FROM wallet_provisions WHERE card_id = ?::uuid AND status = 'ACTIVE'",
                String.class, cardId)).containsExactly(second);
    }

    @Test
    void removing_it_revokes_the_token_and_a_second_remove_is_harmless() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        String token = body(add(cardId, ownerId, DEVICE_ID).andExpect(status().isCreated())).get("token").asText();

        remove(cardId, ownerId).andExpect(status().isNoContent());
        remove(cardId, ownerId).andExpect(status().isNoContent());

        verify(vault).revokeQuietly(token);
        assertThat(activeRows(cardId)).isZero();
    }

    @Test
    void an_opposition_revokes_the_wallet_token() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        String token = body(add(cardId, ownerId, DEVICE_ID).andExpect(status().isCreated())).get("token").asText();

        mvc.perform(post("/api/cards/{id}/oppose", cardId).header(Caller.USER_ID_HEADER, ownerId))
                .andExpect(status().isOk());

        verify(vault).revokeQuietly(token);
        assertThat(activeRows(cardId)).isZero();
    }

    @Test
    void a_blocked_card_cannot_be_added() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        mvc.perform(post("/api/cards/{id}/block", cardId).header(Caller.USER_ID_HEADER, ownerId))
                .andExpect(status().isOk());

        add(cardId, ownerId, DEVICE_ID).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_NOT_ACTIVE"));
        verify(vault, never()).create(any(), anyString(), anyString());
    }

    @Test
    void another_user_and_even_an_agent_are_refused() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();

        add(cardId, UUID.randomUUID().toString(), DEVICE_ID).andExpect(status().isForbidden());
        mvc.perform(post("/api/cards/{id}/wallet", cardId).contentType(MediaType.APPLICATION_JSON)
                        .header(Caller.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(Caller.ROLES_HEADER, "AGENT")
                        .content(json.writeValueAsString(Map.of("deviceId", DEVICE_ID))))
                .andExpect(status().isForbidden());
        remove(cardId, UUID.randomUUID().toString()).andExpect(status().isForbidden());
        verify(vault, never()).create(any(), anyString(), anyString());
    }

    @Test
    void a_short_device_id_is_refused_because_it_is_the_cryptogram_key() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        add(cardId, ownerId, "phone-1").andExpect(status().isBadRequest());
        add(cardId, null, DEVICE_ID).andExpect(status().isUnauthorized());
    }

    @Test
    void a_silent_token_service_gives_503_and_nothing_is_saved() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        when(vault.create(eq(UUID.fromString(cardId)), anyString(), anyString()))
                .thenThrow(WalletRefusedException.tokenServiceUnavailable());

        add(cardId, ownerId, DEVICE_ID).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("TOKEN_SERVICE_UNAVAILABLE"));
        assertThat(activeRows(cardId)).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private JsonNode issueCard() throws Exception {
        return body(mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holderId,
                                "accountId", UUID.randomUUID().toString()))))
                .andExpect(status().isCreated()));
    }

    private ResultActions add(String cardId, String userId, String deviceId) throws Exception {
        var request = post("/api/cards/{id}/wallet", cardId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("deviceId", deviceId)));
        if (userId != null) {
            request.header(Caller.USER_ID_HEADER, userId);
        }
        return mvc.perform(request);
    }

    private ResultActions remove(String cardId, String userId) throws Exception {
        return mvc.perform(delete("/api/cards/{id}/wallet", cardId).header(Caller.USER_ID_HEADER, userId));
    }

    private int activeRows(String cardId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM wallet_provisions WHERE card_id = ?::uuid AND status = 'ACTIVE'", Integer.class, cardId);
        return n == null ? 0 : n;
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
