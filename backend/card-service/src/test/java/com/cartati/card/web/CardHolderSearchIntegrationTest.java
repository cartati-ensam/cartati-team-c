package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CRD-07 (CFL-155): the agent's client list GET /api/cardholders and counters GET /api/cardholders/stats.
 * The tests share one database: each one uses names and phones of its own, and compares counters before/after.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class CardHolderSearchIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    // ── access ────────────────────────────────────────────────────────────────

    @Test
    void only_an_agent_or_an_admin_may_search() throws Exception {
        String client = UUID.randomUUID().toString();
        mvc.perform(get("/api/cardholders").header("X-User-Id", client))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/cardholders").header("X-User-Id", client).header("X-User-Roles", "CLIENT"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/cardholders/stats").header("X-User-Id", client))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/cardholders")).andExpect(status().isUnauthorized());
        mvc.perform(asStaff(get("/api/cardholders"), "ADMIN")).andExpect(status().isOk());
        mvc.perform(asStaff(get("/api/cardholders/stats"), "AGENT")).andExpect(status().isOk());
    }

    // ── search ────────────────────────────────────────────────────────────────

    @Test
    void finds_by_name_in_both_orders_ignoring_case() throws Exception {
        String last = "Zeroual" + suffix();
        String holderId = createHolder("Yasmine", last, phone()).get("id").asText();

        assertThat(ids(search("yasmine " + last.toLowerCase()))).containsExactly(holderId);
        assertThat(ids(search(last.toUpperCase() + " Yasmine"))).containsExactly(holderId);
        assertThat(ids(search(last.substring(2)))).containsExactly(holderId);
    }

    @Test
    void finds_by_part_of_the_phone_number() throws Exception {
        String phone = phone();
        String holderId = createHolder("Omar", "Tazi" + suffix(), phone).get("id").asText();

        assertThat(ids(search(phone))).containsExactly(holderId);
        assertThat(ids(search(phone.substring(3)))).contains(holderId);
    }

    @Test
    void finds_by_the_last_4_digits_of_a_card_and_shows_masked_numbers_only() throws Exception {
        JsonNode holder = createHolder("Salma", "Idrissi" + suffix(), phone());
        String holderId = holder.get("id").asText();
        JsonNode issued = issueCard(holderId);
        String pan = issued.get("pan").asText();

        JsonNode page = search(pan.substring(12));
        assertThat(ids(page)).contains(holderId);
        JsonNode row = rowOf(page, holderId);
        assertThat(row.get("cardsCount").asInt()).isEqualTo(1);
        assertThat(row.get("maskedPans").get(0).asText()).isEqualTo(issued.get("card").get("maskedPan").asText());
        assertThat(row.get("latestCardAt").isNull()).isFalse();
        assertThat(row.get("phoneNumber").asText()).isEqualTo(holder.get("phoneNumber").asText());
        assertThat(page.toString()).doesNotContain(pan);
    }

    @Test
    void a_percent_or_underscore_is_a_plain_character() throws Exception {
        createHolder("Nadia", "Benali" + suffix(), phone());
        assertThat(search("%").get("totalElements").asLong()).isZero();
        assertThat(search("_").get("totalElements").asLong()).isZero();
    }

    @Test
    void without_a_query_everyone_newest_first_with_paging() throws Exception {
        String first = createHolder("Hamza", "Older" + suffix(), phone()).get("id").asText();
        String second = createHolder("Hamza", "Newer" + suffix(), phone()).get("id").asText();

        JsonNode page = json.readTree(mvc.perform(asStaff(get("/api/cardholders"), "AGENT")
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andReturn().getResponse().getContentAsString());
        assertThat(ids(page)).containsExactly(second, first);
        assertThat(page.get("totalElements").asLong()).isGreaterThanOrEqualTo(2);
        JsonNode row = rowOf(page, second);
        assertThat(row.get("cardsCount").asInt()).isZero();
        assertThat(row.get("latestCardAt").isNull()).isTrue();
    }

    @Test
    void bad_paging_or_a_too_long_query_gives_400() throws Exception {
        mvc.perform(asStaff(get("/api/cardholders"), "AGENT").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(asStaff(get("/api/cardholders"), "AGENT").param("q", "x".repeat(101)))
                .andExpect(status().isBadRequest());
    }

    // ── stats ─────────────────────────────────────────────────────────────────

    @Test
    void stats_count_cardholders_cards_of_the_month_and_oppositions() throws Exception {
        JsonNode before = stats();
        String holderId = createHolder("Karim", "Fassi" + suffix(), phone()).get("id").asText();
        String cardId = issueCard(holderId).get("card").get("id").asText();
        issueCard(holderId);
        mvc.perform(asStaff(post("/api/cards/{id}/oppose", cardId), "AGENT")).andExpect(status().isOk());

        JsonNode after = stats();
        assertThat(after.get("clients").asLong() - before.get("clients").asLong()).isEqualTo(1);
        assertThat(after.get("createdThisMonth").asLong() - before.get("createdThisMonth").asLong()).isEqualTo(1);
        assertThat(after.get("cardsIssuedThisMonth").asLong() - before.get("cardsIssuedThisMonth").asLong())
                .isEqualTo(2);
        assertThat(after.get("opposedCards").asLong() - before.get("opposedCards").asLong()).isEqualTo(1);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static MockHttpServletRequestBuilder asStaff(MockHttpServletRequestBuilder request, String role) {
        return request.header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", role);
    }

    private JsonNode search(String q) throws Exception {
        return json.readTree(mvc.perform(asStaff(get("/api/cardholders"), "AGENT").param("q", q))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode stats() throws Exception {
        return json.readTree(mvc.perform(asStaff(get("/api/cardholders/stats"), "AGENT"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode createHolder(String first, String last, String phone) throws Exception {
        return json.readTree(mvc.perform(post("/api/cardholders").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", UUID.randomUUID(),
                                "firstName", first, "lastName", last, "phoneNumber", phone))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode issueCard(String holderId) throws Exception {
        return json.readTree(mvc.perform(post("/api/cards").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("holderId", holderId,
                                "accountId", UUID.randomUUID()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("content").forEach(row -> ids.add(row.get("id").asText()));
        return ids;
    }

    private static JsonNode rowOf(JsonNode page, String holderId) {
        for (JsonNode row : page.get("content")) {
            if (row.get("id").asText().equals(holderId)) {
                return row;
            }
        }
        throw new AssertionError("no row for " + holderId);
    }

    /** Letters only, so that a name never matches a phone number or the 4 digits of a card. */
    private static String suffix() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            text.append((char) ('a' + ThreadLocalRandom.current().nextInt(26)));
        }
        return text.toString();
    }

    private static String phone() {
        return "06" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
