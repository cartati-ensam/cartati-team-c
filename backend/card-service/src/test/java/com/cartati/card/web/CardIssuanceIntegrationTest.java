package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.card.service.CardCrypto;
import com.cartati.card.service.Luhn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Cardholders and card issuance through the HTTP API, on a real PostgreSQL (CFL-71). */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class CardIssuanceIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CardCrypto crypto;

    @Test
    void create_and_read_a_cardholder() throws Exception {
        UUID userId = UUID.randomUUID();
        JsonNode holder = createHolder(userId);

        assertThat(holder.get("firstName").asText()).isEqualTo("Amina");
        mvc.perform(get("/api/cardholders/{id}", holder.get("id").asText()).header("X-User-Id", userId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.firstName").value("Amina"))
                .andExpect(jsonPath("$.lastName").value("Alaoui"))
                .andExpect(jsonPath("$.phoneNumber").value("0612345678"));
    }

    @Test
    void name_and_phone_are_required_and_the_phone_has_10_digits() throws Exception {
        mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.firstName").exists())
                .andExpect(jsonPath("$.errors.phoneNumber").exists());
        mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID(), "firstName", "A",
                                "lastName", "B", "phoneNumber", "06123"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.phoneNumber").exists());
    }

    @Test
    void only_the_holder_or_an_agent_reads_a_cardholder_and_its_cards() throws Exception {
        UUID userId = UUID.randomUUID();
        String holderId = createHolder(userId).get("id").asText();
        String stranger = UUID.randomUUID().toString();

        mvc.perform(get("/api/cardholders/{id}", holderId).header("X-User-Id", stranger))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/cardholders/{id}/cards", holderId).header("X-User-Id", stranger))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/cardholders/{id}", holderId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cardholders/{id}/cards", holderId)
                        .header("X-User-Id", stranger).header("X-User-Roles", "AGENT"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/cardholders/{id}", holderId)
                        .header("X-User-Id", stranger).header("X-User-Roles", "ADMIN"))
                .andExpect(status().isOk());
    }

    @Test
    void a_user_can_be_a_cardholder_only_once() throws Exception {
        UUID userId = UUID.randomUUID();
        createHolder(userId);

        mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", userId,
                                "firstName", "Amina", "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARDHOLDER_ALREADY_EXISTS"));
    }

    @Test
    void unknown_cardholder_gives_404() throws Exception {
        mvc.perform(get("/api/cardholders/{id}", UUID.randomUUID())
                        .header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARDHOLDER_NOT_FOUND"));
    }

    @Test
    void missing_user_id_gives_400() throws Exception {
        mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void issue_a_card(CapturedOutput output) throws Exception {
        UUID userId = UUID.randomUUID();
        UUID holderId = UUID.fromString(createHolder(userId).get("id").asText());
        UUID accountId = UUID.randomUUID();

        String body = mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holderId, "accountId", accountId))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        JsonNode issued = json.readTree(body);
        String pan = issued.get("pan").asText();
        String cvv = issued.get("cvv").asText();
        JsonNode card = issued.get("card");
        YearMonth expected = YearMonth.now(ZoneOffset.UTC).plusYears(3);

        // the number: our BIN, 16 digits, Luhn-valid; CVV 3 digits; expiry in 3 years
        assertThat(pan).hasSize(16).startsWith("497010");
        assertThat(Luhn.isValid(pan)).isTrue();
        assertThat(cvv).matches("[0-9]{3}");
        assertThat(card.get("maskedPan").asText()).isEqualTo(pan.substring(0, 6) + "******" + pan.substring(12));
        assertThat(card.get("expiryMonth").asInt()).isEqualTo(expected.getMonthValue());
        assertThat(card.get("expiryYear").asInt()).isEqualTo(expected.getYear());
        assertThat(card.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(card.get("productType").asText()).isEqualTo("CLASSIC");

        // the database: no clear number or CVV, only the encrypted number and the HMACs
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT pan_encrypted, pan_hash, cvv_hmac FROM cards WHERE id = ?::uuid", card.get("id").asText());
        assertThat(crypto.decryptPan((byte[]) row.get("pan_encrypted"))).isEqualTo(pan);
        assertThat(row.get("pan_hash")).isEqualTo(crypto.panHash(pan));
        assertThat(row.get("cvv_hmac")).isEqualTo(crypto.cvvHmac(pan, cvv));
        assertThat(row.toString()).doesNotContain(pan);

        // the first history row, and nothing secret in the logs
        assertThat(jdbc.queryForObject("SELECT to_status FROM card_status_history WHERE card_id = ?::uuid",
                String.class, card.get("id").asText())).isEqualTo("ACTIVE");
        assertThat(output.getAll()).doesNotContain(pan).contains(card.get("maskedPan").asText());

        // reading the card back: masked only, never the number or the CVV
        mvc.perform(get("/api/cards/{id}", card.get("id").asText()).header("X-User-Id", userId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maskedPan").value(card.get("maskedPan").asText()))
                .andExpect(jsonPath("$.pan").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist());
        mvc.perform(get("/api/cardholders/{id}/cards", holderId).header("X-User-Id", userId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].pan").doesNotExist());
    }

    @Test
    void a_card_for_an_unknown_holder_gives_404() throws Exception {
        mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                Map.of("holderId", UUID.randomUUID(), "accountId", UUID.randomUUID()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARDHOLDER_NOT_FOUND"));
    }

    @Test
    void unknown_card_gives_404() throws Exception {
        mvc.perform(get("/api/cards/{id}", UUID.randomUUID()).header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARD_NOT_FOUND"));
    }

    private JsonNode createHolder(UUID userId) throws Exception {
        String body = mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", userId,
                                "firstName", "Amina", "lastName", "Alaoui", "phoneNumber", "0612345678"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }
}
