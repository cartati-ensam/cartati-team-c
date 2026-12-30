package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import com.cartati.card.service.CardCrypto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-167: the holder sees the full details of his own card after typing his e-code. The CVV is derived again,
 * never stored; the e-code is a BCrypt hash; 5 wrong tries lock it; staff resets it but never sees anything.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class CardDetailsIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String ECODE = "482916";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CardCrypto crypto;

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

    @Test
    void the_holder_sets_his_ecode_then_sees_the_same_number_and_cvv_as_on_the_issuance_letter() throws Exception {
        JsonNode issued = issueCard();
        String cardId = issued.get("card").get("id").asText();

        ecodeStatus(ownerId).andExpect(jsonPath("$.set").value(false)).andExpect(jsonPath("$.locked").value(false));
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());
        ecodeStatus(ownerId).andExpect(jsonPath("$.set").value(true));

        JsonNode details = body(reveal(cardId, ownerId, ECODE)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")));
        assertThat(details.get("pan").asText()).isEqualTo(issued.get("pan").asText());
        assertThat(details.get("cvv").asText()).isEqualTo(issued.get("cvv").asText());
        assertThat(details.get("cvvAvailable").asBoolean()).isTrue();
        assertThat(details.get("expiry").asText()).matches("(0[1-9]|1[0-2])/[0-9]{2}");
        assertThat(details.get("holderName").asText()).isEqualTo("Amina Alaoui");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM card_detail_views WHERE card_id = ?::uuid AND viewed_by = ?::uuid",
                Integer.class, cardId, ownerId)).isEqualTo(1);
        String hash = jdbc.queryForObject("SELECT code_hash FROM holder_ecodes WHERE holder_id = ?::uuid",
                String.class, holderId);
        assertThat(hash).startsWith("$2").doesNotContain(ECODE);
    }

    @Test
    void the_card_check_accepts_the_cvv_shown_to_the_holder() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());
        JsonNode details = body(reveal(cardId, ownerId, ECODE).andExpect(status().isOk()));

        mvc.perform(post("/internal/v1/cards/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "transactionId", UUID.randomUUID().toString(),
                                "pan", details.get("pan").asText(),
                                "expiry", details.get("expiry").asText(),
                                "cvv", details.get("cvv").asText(),
                                "amountMinor", 1000))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("OK"));
    }

    @Test
    void five_wrong_ecodes_lock_it_and_a_right_one_resets_the_counter_before() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());

        reveal(cardId, ownerId, "111111").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ECODE_INVALID"));
        reveal(cardId, ownerId, ECODE).andExpect(status().isOk());   // the counter goes back to zero

        for (int i = 4; i >= 1; i--) {
            reveal(cardId, ownerId, "000000").andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.detail").value("E-code incorrect : " + i + " essai(s) restant(s)"));
        }
        reveal(cardId, ownerId, "000000").andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("ECODE_LOCKED"));
        reveal(cardId, ownerId, ECODE).andExpect(status().isLocked());   // even the right code, once locked
        ecodeStatus(ownerId).andExpect(jsonPath("$.locked").value(true));
    }

    @Test
    void an_agent_resets_a_locked_ecode_and_the_holder_chooses_a_new_one() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());
        for (int i = 0; i < 5; i++) {
            reveal(cardId, ownerId, "000000");
        }

        mvc.perform(delete("/api/cardholders/{id}/ecode", holderId)
                        .header(Caller.USER_ID_HEADER, ownerId))
                .andExpect(status().isForbidden());   // the holder cannot unlock himself
        mvc.perform(delete("/api/cardholders/{id}/ecode", holderId)
                        .header(Caller.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(Caller.ROLES_HEADER, "AGENT"))
                .andExpect(status().isNoContent());

        ecodeStatus(ownerId).andExpect(jsonPath("$.set").value(false));
        setEcode(ownerId, "739251").andExpect(status().isNoContent());
        reveal(cardId, ownerId, "739251").andExpect(status().isOk());
    }

    @Test
    void staff_and_strangers_never_see_the_details() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());

        reveal(cardId, UUID.randomUUID().toString(), ECODE).andExpect(status().isForbidden());
        mvc.perform(post("/api/cards/{id}/details", cardId).contentType(MediaType.APPLICATION_JSON)
                        .header(Caller.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(Caller.ROLES_HEADER, "ADMIN")
                        .content(json.writeValueAsString(Map.of("code", ECODE))))
                .andExpect(status().isForbidden());
        reveal(cardId, null, ECODE).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM card_detail_views WHERE card_id = ?::uuid", Integer.class,
                cardId)).isZero();
    }

    @Test
    void a_card_issued_before_cfl_167_shows_its_original_cvv_the_same_every_time() throws Exception {
        JsonNode issued = issueCard();
        String cardId = issued.get("card").get("id").asText();
        String pan = issued.get("pan").asText();
        String randomCvv = String.format("%03d", (Integer.parseInt(issued.get("cvv").asText()) + 1) % 1000);
        String stored = crypto.cvvHmac(pan, randomCvv);
        jdbc.update("UPDATE cards SET cvv_hmac = ? WHERE id = ?::uuid", stored, cardId);
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());

        reveal(cardId, ownerId, "000000").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.cvv").doesNotExist());
        for (int display = 1; display <= 2; display++) {
            reveal(cardId, ownerId, ECODE).andExpect(status().isOk())
                    .andExpect(jsonPath("$.pan").value(pan))
                    .andExpect(jsonPath("$.cvvAvailable").value(true))
                    .andExpect(jsonPath("$.cvv").value(randomCvv));
        }
        assertThat(jdbc.queryForObject("SELECT cvv_hmac FROM cards WHERE id = ?::uuid", String.class, cardId))
                .as("showing the CVV never changes the card").isEqualTo(stored);
        verify(pan, issued.get("card").get("expiryMonth").asInt(), issued.get("card").get("expiryYear").asInt(), randomCvv)
                .andExpect(jsonPath("$.result").value("OK"));
    }

    @Test
    void a_cvv_made_with_another_key_is_said_unavailable() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        jdbc.update("UPDATE cards SET cvv_hmac = ? WHERE id = ?::uuid", "0".repeat(64), cardId);
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());

        reveal(cardId, ownerId, ECODE).andExpect(status().isOk())
                .andExpect(jsonPath("$.cvvAvailable").value(false))
                .andExpect(jsonPath("$.cvv").doesNotExist());
    }

    @Test
    void no_ecode_yet_an_opposed_card_and_weak_codes_are_refused() throws Exception {
        String cardId = issueCard().get("card").get("id").asText();
        reveal(cardId, ownerId, ECODE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ECODE_NOT_SET"));

        setEcode(ownerId, "12345").andExpect(status().isBadRequest());
        setEcode(ownerId, "abcdef").andExpect(status().isBadRequest());
        setEcode(ownerId, "777777").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ECODE_TOO_SIMPLE"));
        setEcode(ownerId, "123456").andExpect(status().isBadRequest());
        setEcode(ownerId, ECODE).andExpect(status().isNoContent());
        setEcode(ownerId, "739251").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ECODE_ALREADY_SET"));

        mvc.perform(post("/api/cards/{id}/oppose", cardId).header(Caller.USER_ID_HEADER, ownerId))
                .andExpect(status().isOk());
        reveal(cardId, ownerId, ECODE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_NOT_ACTIVE"));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private JsonNode issueCard() throws Exception {
        return body(mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holderId,
                                "accountId", UUID.randomUUID().toString()))))
                .andExpect(status().isCreated()));
    }

    private ResultActions verify(String pan, int month, int year, String cvv) throws Exception {
        return mvc.perform(post("/internal/v1/cards/verify").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("transactionId", UUID.randomUUID().toString(), "pan", pan,
                        "expiry", String.format("%02d/%02d", month, year % 100), "cvv", cvv, "amountMinor", 1000))))
                .andExpect(status().isOk());
    }

    private ResultActions setEcode(String userId, String code) throws Exception {
        return mvc.perform(put("/api/cardholders/me/ecode").contentType(MediaType.APPLICATION_JSON)
                .header(Caller.USER_ID_HEADER, userId)
                .content(json.writeValueAsString(Map.of("code", code))));
    }

    private ResultActions ecodeStatus(String userId) throws Exception {
        return mvc.perform(get("/api/cardholders/me/ecode").header(Caller.USER_ID_HEADER, userId))
                .andExpect(status().isOk());
    }

    private ResultActions reveal(String cardId, String userId, String code) throws Exception {
        var request = post("/api/cards/{id}/details", cardId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", code)));
        if (userId != null) {
            request.header(Caller.USER_ID_HEADER, userId);
        }
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
