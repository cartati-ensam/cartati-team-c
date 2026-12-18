package com.cartati.issuer.authorization.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.support.TestBeans;
import com.cartati.issuer.authorization.support.TestClock;

/**
 * CFL-156 (ISS-05): GET /api/issuer/cards/{cardId}/usage. The test clock is at 2027-02-14T10:00:00Z (UTC),
 * the amounts are written straight into daily_spend, as an approved payment does.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class CardUsageTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 2, 14);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestClock clock;

    private UUID owner;
    private UUID cardId;

    @BeforeEach
    void aCardOnTheOwnersAccount() {
        clock.reset();
        owner = UUID.randomUUID();
        UUID account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 0, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, owner);
        cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 50000, 200000, 0)
                """, cardId, account);
    }

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    @Test
    void the_owner_sees_what_the_card_spent_today_and_this_month() throws Exception {
        spent(TODAY, 45_000L);
        spent(TODAY.minusDays(1), 30_000L);
        spent(TODAY.withDayOfMonth(1), 5_000L);
        spent(TODAY.withDayOfMonth(1).minusDays(1), 99_999L);   // January: not this month

        usage(cardId, owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cardId").value(cardId.toString()))
                .andExpect(jsonPath("$.spentTodayMinor").value(45_000))
                .andExpect(jsonPath("$.spentThisMonthMinor").value(80_000));
    }

    @Test
    void a_card_that_spent_nothing_gets_zero_and_zero() throws Exception {
        usage(cardId, owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.spentTodayMinor").value(0))
                .andExpect(jsonPath("$.spentThisMonthMinor").value(0));
    }

    @Test
    void the_day_changes_at_midnight_utc() throws Exception {
        spent(TODAY, 45_000L);
        clock.advance(Duration.ofHours(14));   // 2027-02-15T00:00:00Z

        usage(cardId, owner)
                .andExpect(jsonPath("$.spentTodayMinor").value(0))
                .andExpect(jsonPath("$.spentThisMonthMinor").value(45_000));
    }

    @Test
    void the_month_starts_again_on_the_first() throws Exception {
        spent(TODAY, 45_000L);
        clock.advance(Duration.ofDays(14).plusHours(14));   // 2027-03-01T00:00:00Z

        usage(cardId, owner)
                .andExpect(jsonPath("$.spentTodayMinor").value(0))
                .andExpect(jsonPath("$.spentThisMonthMinor").value(0));
    }

    @Test
    void another_user_cannot_see_the_usage_of_the_card() throws Exception {
        spent(TODAY, 45_000L);

        usage(cardId, UUID.randomUUID())
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.spentTodayMinor").doesNotExist());
    }

    @Test
    void an_unknown_card_is_404() throws Exception {
        usage(UUID.randomUUID(), owner)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void without_x_user_id_it_is_401() throws Exception {
        mvc.perform(get(path(cardId)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void a_card_id_that_is_not_a_uuid_is_400() throws Exception {
        mvc.perform(get("/api/issuer/cards/not-a-uuid/usage").header(AccountController.USER_ID, owner.toString()))
                .andExpect(status().isBadRequest());
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions usage(UUID card, UUID userId) throws Exception {
        return mvc.perform(get(path(card)).header(AccountController.USER_ID, userId.toString()));
    }

    private static String path(UUID card) {
        return "/api/issuer/cards/" + card + "/usage";
    }

    private void spent(LocalDate day, long amountCents) {
        jdbc.update("INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (?, ?, ?)",
                cardId, day, amountCents);
    }
}
