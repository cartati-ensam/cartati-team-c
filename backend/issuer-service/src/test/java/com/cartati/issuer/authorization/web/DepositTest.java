package com.cartati.issuer.authorization.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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

import com.cartati.issuer.authorization.dto.AccountResponse;
import com.cartati.issuer.authorization.dto.DepositRequest;
import com.cartati.issuer.authorization.service.AccountService;
import com.cartati.issuer.authorization.service.DepositService;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * CFL-156 (ISS-04): POST /api/issuer/accounts/{accountId}/deposits, called like the gateway would
 * (the gateway already keeps POST /api/issuer/accounts/** to AGENT and ADMIN). Real JSON, real PostgreSQL.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class DepositTest {

    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DepositService depositService;
    @Autowired AccountService accountService;

    private final UUID agent = UUID.randomUUID();

    // ── the deposit ─────────────────────────────────────────────────────────

    @Test
    void an_agent_deposits_cash_and_gets_the_new_balance() throws Exception {
        UUID account = account("CHECKING", 50_000L, 10_000L, "ACTIVE");

        deposit(account, agent, key(), body(100_000L, "Dépôt espèces"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(account.toString()))
                .andExpect(jsonPath("$.balanceMinor").value(150_000))
                .andExpect(jsonPath("$.holdMinor").value(10_000))
                .andExpect(jsonPath("$.availableMinor").value(140_000))
                .andExpect(jsonPath("$.currency").value("MAD"));

        assertThat(balance(account)).isEqualTo(150_000L);
    }

    @Test
    void the_deposit_keeps_who_made_it_and_writes_one_ledger_line() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");
        String key = key();

        deposit(account, agent, key, body(100_000L, "Dépôt espèces")).andExpect(status().isOk());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT id, account_id, amount_cents, currency, label, created_by FROM deposits WHERE idempotency_key = ?",
                key);
        assertThat(row)
                .containsEntry("account_id", account)
                .containsEntry("amount_cents", 100_000L)
                .containsEntry("currency", "MAD")
                .containsEntry("label", "Dépôt espèces")
                .containsEntry("created_by", agent);
        Map<String, Object> line = jdbc.queryForMap(
                "SELECT account_id, transaction_id, entry_type, amount_cents FROM ledger_entries WHERE operation_id = ?",
                row.get("id"));
        assertThat(line)
                .containsEntry("account_id", account)
                .containsEntry("entry_type", "DEPOSIT")
                .containsEntry("amount_cents", 100_000L);
        assertThat(line.get("transaction_id")).isNull();
    }

    @Test
    void a_deposit_without_label_is_accepted() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        deposit(account, agent, key(), "{\"amountMinor\":2500,\"currency\":\"MAD\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinor").value(2_500));
    }

    // ── retries ─────────────────────────────────────────────────────────────

    @Test
    void the_same_deposit_sent_twice_credits_once() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");
        String key = key();

        deposit(account, agent, key, body(100_000L, "Dépôt espèces")).andExpect(status().isOk());
        deposit(account, agent, key, body(100_000L, "Dépôt espèces"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinor").value(100_000));

        assertThat(balance(account)).isEqualTo(100_000L);
        assertThat(depositsWithKey(key)).isEqualTo(1);
        assertThat(ledgerLines(account)).isEqualTo(1);
    }

    @Test
    void the_same_key_with_another_amount_is_a_conflict_and_credits_nothing_more() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");
        String key = key();
        deposit(account, agent, key, body(100_000L, null)).andExpect(status().isOk());

        deposit(account, agent, key, body(200_000L, null))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        assertThat(balance(account)).isEqualTo(100_000L);
    }

    @Test
    void the_same_key_on_another_account_is_a_conflict() throws Exception {
        UUID first = account("CHECKING", 0L, 0L, "ACTIVE");
        UUID second = account("CHECKING", 0L, 0L, "ACTIVE");
        String key = key();
        deposit(first, agent, key, body(100_000L, null)).andExpect(status().isOk());

        deposit(second, agent, key, body(100_000L, null)).andExpect(status().isConflict());

        assertThat(balance(second)).isZero();
    }

    @Test
    void the_same_deposit_sent_twice_at_the_same_time_credits_once() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");
        String key = key();
        DepositRequest request = new DepositRequest(100_000L, "MAD", "Dépôt espèces");

        CompletableFuture<AccountResponse> a =
                CompletableFuture.supplyAsync(() -> depositService.deposit(agent, account, key, request));
        CompletableFuture<AccountResponse> b =
                CompletableFuture.supplyAsync(() -> depositService.deposit(agent, account, key, request));
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);

        assertThat(balance(account)).isEqualTo(100_000L);
        assertThat(depositsWithKey(key)).isEqualTo(1);
        assertThat(ledgerLines(account)).isEqualTo(1);
    }

    @Test
    void many_deposits_at_the_same_time_lose_no_money() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");
        DepositRequest request = new DepositRequest(1_000L, "MAD", null);

        List<CompletableFuture<AccountResponse>> all = java.util.stream.IntStream.range(0, 10)
                .mapToObj(i -> CompletableFuture.supplyAsync(
                        () -> depositService.deposit(agent, account, key(), request)))
                .toList();
        for (CompletableFuture<AccountResponse> one : all) {
            one.get(20, TimeUnit.SECONDS);
        }

        assertThat(balance(account)).isEqualTo(10_000L);
        assertThat(ledgerLines(account)).isEqualTo(10);
    }

    // ── business refusals (422) ─────────────────────────────────────────────

    @Test
    void a_closed_account_receives_nothing() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "CLOSED");

        deposit(account, agent, key(), body(100_000L, null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("ACCOUNT_CLOSED"));

        assertThat(balance(account)).isZero();
        assertThat(ledgerLines(account)).isZero();
    }

    @Test
    void a_prepaid_account_cannot_go_above_the_max_balance_of_its_card() throws Exception {
        UUID account = account("PREPAID", 400_000L, 0L, "ACTIVE");
        card(account, 500_000L);

        deposit(account, agent, key(), body(100_001L, null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MAX_BALANCE_EXCEEDED"));
        assertThat(balance(account)).isEqualTo(400_000L);

        // exactly the max is allowed
        deposit(account, agent, key(), body(100_000L, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinor").value(500_000));
    }

    @Test
    void a_prepaid_account_whose_card_limit_is_not_known_yet_is_credited() throws Exception {
        UUID account = account("PREPAID", 0L, 0L, "ACTIVE");

        deposit(account, agent, key(), body(900_000L, null)).andExpect(status().isOk());
    }

    @Test
    void the_max_balance_does_not_apply_to_a_current_account() throws Exception {
        UUID account = account("CHECKING", 400_000L, 0L, "ACTIVE");
        card(account, 500_000L);

        deposit(account, agent, key(), body(200_000L, null)).andExpect(status().isOk());
    }

    // ── refused requests ────────────────────────────────────────────────────

    @Test
    void an_unknown_account_is_404() throws Exception {
        deposit(UUID.randomUUID(), agent, key(), body(100_000L, null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void without_x_user_id_it_is_401_and_nothing_is_credited() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        mvc.perform(post(path(account)).contentType(MediaType.APPLICATION_JSON)
                        .header(AccountController.IDEMPOTENCY_KEY, key())
                        .content(body(100_000L, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        assertThat(balance(account)).isZero();
    }

    @Test
    void without_idempotency_key_it_is_400() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        mvc.perform(post(path(account)).contentType(MediaType.APPLICATION_JSON)
                        .header(AccountController.USER_ID, agent.toString())
                        .content(body(100_000L, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Idempotency-Key")));

        assertThat(balance(account)).isZero();
    }

    @Test
    void a_zero_or_negative_amount_is_400() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        deposit(account, agent, key(), body(0L, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        deposit(account, agent, key(), body(-100L, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.amountMinor").exists());

        assertThat(balance(account)).isZero();
    }

    @Test
    void a_missing_amount_or_another_currency_is_400() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        deposit(account, agent, key(), "{\"currency\":\"MAD\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        deposit(account, agent, key(), "{\"amountMinor\":100,\"currency\":\"EUR\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currency").exists());
    }

    @Test
    void a_label_longer_than_100_characters_is_400() throws Exception {
        UUID account = account("CHECKING", 0L, 0L, "ACTIVE");

        deposit(account, agent, key(), body(100L, "x".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.label").exists());
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions deposit(UUID account, UUID agentId, String key, String json) throws Exception {
        return mvc.perform(post(path(account)).contentType(MediaType.APPLICATION_JSON)
                .header(AccountController.USER_ID, agentId.toString())
                .header(AccountController.IDEMPOTENCY_KEY, key)
                .content(json));
    }

    private static String path(UUID account) {
        return "/api/issuer/accounts/" + account + "/deposits";
    }

    private static String body(long amountMinor, String label) {
        return "{\"amountMinor\":" + amountMinor + ",\"currency\":\"MAD\""
                + (label == null ? "" : ",\"label\":\"" + label + "\"") + "}";
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private UUID account(String type, long balanceCents, long holdCents, String status) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, hold_cents, status, owner_user_id, agent_id)
                VALUES (?, ?, ?, ?, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class, type, balanceCents, holdCents, status);
    }

    private void card(UUID account, long maxBalanceCents) {
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (gen_random_uuid(), ?, 50000, 200000, ?, 0)
                """, account, maxBalanceCents);
    }

    private long balance(UUID account) {
        return jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, account);
    }

    private int depositsWithKey(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM deposits WHERE idempotency_key = ?", Integer.class, key);
    }

    private int ledgerLines(UUID account) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE account_id = ?", Integer.class, account);
    }
}
