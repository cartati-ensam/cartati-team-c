package com.cartati.issuer.authorization.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.dto.TopUpRequest;
import com.cartati.issuer.authorization.dto.TopUpResponse;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.service.TopUpService;
import com.cartati.issuer.authorization.support.TestBeans;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CFL-121 (ISS-03): POST /api/issuer/prepaid/{cardId}/topup, called like the gateway would.
 * Real JSON, real PostgreSQL. By default: 1 000,00 MAD on the current account, 300,00 on the prepaid card,
 * which may hold 5 000,00.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class TopUpTest {

    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;
    private static final long MAX = 500_000L;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TopUpService service;
    @Autowired CardOperationPublisher publisher;
    @Autowired TransactionTemplate transaction;
    @Autowired ObjectMapper json;

    private final UUID owner = UUID.randomUUID();
    private UUID source;
    private UUID prepaid;
    private UUID card;

    @BeforeEach
    void aCurrentAccountAndAPrepaidCard() {
        source = account("CHECKING", 100_000L, 0L, "ACTIVE", owner);
        prepaid = account("PREPAID", 30_000L, 0L, "ACTIVE", owner);
        card = card(prepaid, MAX);
    }

    // ── the top-up ──────────────────────────────────────────────────────────

    @Test
    void the_money_moves_from_the_current_account_to_the_prepaid_card() throws Exception {
        UUID key = UUID.randomUUID();

        topUp(key, 20_000L)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))   // the fields of the contract, nothing more
                .andExpect(jsonPath("$.topupId").value(key.toString()))
                .andExpect(jsonPath("$.cardId").value(card.toString()))
                .andExpect(jsonPath("$.amountMinor").value(20_000))
                .andExpect(jsonPath("$.prepaidBalanceMinor").value(50_000))
                .andExpect(jsonPath("$.sourceAvailableMinor").value(80_000))
                .andExpect(jsonPath("$.createdAt").value("2027-02-14T10:00:00Z"));

        assertBalances(80_000L, 50_000L);
    }

    @Test
    void the_top_up_is_kept_with_one_ledger_line_per_account() throws Exception {
        UUID key = UUID.randomUUID();

        topUp(key, 20_000L).andExpect(status().isOk());

        assertThat(jdbc.queryForMap("SELECT * FROM topups WHERE id = ?", key))
                .containsEntry("card_id", card)
                .containsEntry("account_id", prepaid)
                .containsEntry("source_account_id", source)
                .containsEntry("amount_cents", 20_000L)
                .containsEntry("currency", "MAD")
                .containsEntry("idempotency_key", key.toString());
        List<Map<String, Object>> lines = jdbc.queryForList("""
                SELECT account_id, transaction_id, entry_type, amount_cents FROM ledger_entries
                WHERE operation_id = ? ORDER BY entry_type
                """, key);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).containsEntry("entry_type", "TOPUP").containsEntry("account_id", prepaid)
                .containsEntry("amount_cents", 20_000L).containsEntry("transaction_id", null);
        assertThat(lines.get(1)).containsEntry("entry_type", "TOPUP_DEBIT").containsEntry("account_id", source)
                .containsEntry("amount_cents", 20_000L).containsEntry("transaction_id", null);
    }

    @Test
    void the_card_history_gets_one_event_topup_creditee() throws Exception {
        jdbc.update("UPDATE accounts SET hold_cents = 5000 WHERE id = ?", prepaid);
        UUID key = UUID.randomUUID();

        topUp(key, 20_000L).andExpect(status().isOk());

        List<JsonNode> events = events(key);
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        List<String> fields = new ArrayList<>();
        event.fieldNames().forEachRemaining(fields::add);
        // no transactionId, merchantId nor refusalCode: the schema leaves them out for a TOPUP
        assertThat(fields).containsExactlyInAnyOrder("eventId", "eventType", "schemaVersion", "occurredAt",
                "operationId", "type", "cardId", "status", "amountMinor", "currency", "balanceAfterMinor");
        assertThat(event.get("eventType").asText()).isEqualTo("card.operation.recorded");
        assertThat(event.get("type").asText()).isEqualTo("TOPUP");
        assertThat(event.get("status").asText()).isEqualTo("CREDITEE");
        assertThat(event.get("cardId").asText()).isEqualTo(card.toString());
        assertThat(event.get("amountMinor").asLong()).isEqualTo(20_000L);
        assertThat(event.get("currency").asText()).isEqualTo("MAD");
        assertThat(event.get("occurredAt").asText()).isEqualTo("2027-02-14T10:00:00Z");
        assertThat(event.get("balanceAfterMinor").asLong())
                .as("available on the prepaid account: 300 + 200 − 50 reserved").isEqualTo(45_000L);
    }

    @Test
    void the_event_cannot_be_written_outside_the_transaction_of_the_top_up() {
        assertThatThrownBy(() -> publisher.cardToppedUp(null, null))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ── the limit of the identification level ───────────────────────────────

    @Test
    void the_limit_depends_on_the_card_and_can_be_reached_but_not_exceeded() throws Exception {
        UUID anonymous = card(account("PREPAID", 30_000L, 0L, "ACTIVE", owner), 50_000L);
        UUID verified = card(account("PREPAID", 30_000L, 0L, "ACTIVE", owner), 200_000L);

        refused(topUp(anonymous, source, UUID.randomUUID(), 20_001L), 422, "MAX_BALANCE_EXCEEDED");
        topUp(anonymous, source, UUID.randomUUID(), 20_000L)     // exactly the limit
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prepaidBalanceMinor").value(50_000));
        topUp(verified, source, UUID.randomUUID(), 20_001L)      // same amount, higher level
                .andExpect(status().isOk());
    }

    @Test
    void the_limit_counts_the_money_already_reserved_on_the_card() throws Exception {
        jdbc.update("UPDATE accounts SET balance_cents = ?, hold_cents = 20000 WHERE id = ?", MAX, prepaid);

        refused(topUp(UUID.randomUUID(), 1L), 422, "MAX_BALANCE_EXCEEDED");
    }

    @Test
    void without_a_known_limit_the_top_up_is_refused() throws Exception {
        UUID noLimit = card(prepaid, null);

        refused(topUp(noLimit, source, UUID.randomUUID(), 100L), 422, "MAX_BALANCE_EXCEEDED")
                .andExpect(jsonPath("$.title").value("Plafond de solde inconnu"));

        assertBalances(100_000L, 30_000L);
    }

    // ── retries ─────────────────────────────────────────────────────────────

    @Test
    void the_same_top_up_sent_twice_moves_the_money_once_and_gets_the_same_answer() throws Exception {
        UUID key = UUID.randomUUID();

        String first = topUp(key, 80_000L).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        // 200,00 left: a second debit would be refused, the retry is not
        String second = topUp(key, 80_000L).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertBalances(20_000L, 110_000L);
        assertThat(ledgerLines(key)).isEqualTo(2);
        assertThat(events(key)).hasSize(1);
    }

    @Test
    void the_same_key_with_other_data_is_a_conflict_and_moves_nothing_more() throws Exception {
        UUID key = UUID.randomUUID();
        UUID otherSource = account("CHECKING", 100_000L, 0L, "ACTIVE", owner);
        UUID otherCard = card(account("PREPAID", 0L, 0L, "ACTIVE", owner), MAX);
        topUp(key, 20_000L).andExpect(status().isOk());

        refused(topUp(key, 30_000L), 409, "IDEMPOTENCY_CONFLICT");
        refused(topUp(card, otherSource, key, 20_000L), 409, "IDEMPOTENCY_CONFLICT");
        refused(topUp(otherCard, source, key, 20_000L), 409, "IDEMPOTENCY_CONFLICT");

        assertBalances(80_000L, 50_000L);
        assertThat(balance(otherSource)).isEqualTo(100_000L);
    }

    @Test
    void the_key_of_another_user_shows_nothing_of_the_top_up() throws Exception {
        UUID key = UUID.randomUUID();
        topUp(key, 20_000L).andExpect(status().isOk());

        refused(topUpAs(UUID.randomUUID(), card, source, key, 20_000L), 403, "FORBIDDEN")
                .andExpect(jsonPath("$.prepaidBalanceMinor").doesNotExist());
    }

    @Test
    void the_same_top_up_sent_twice_at_the_same_time_moves_the_money_once() throws Exception {
        UUID key = UUID.randomUUID();
        // 800,00 of 1 000,00: the second one would be refused if it did not find the first
        List<CompletableFuture<TopUpResponse>> both = atOnce(2, i -> key, 80_000L);

        assertThat(both.get(0).get(20, TimeUnit.SECONDS)).isEqualTo(both.get(1).get(20, TimeUnit.SECONDS));
        assertBalances(20_000L, 110_000L);
        assertThat(ledgerLines(key)).isEqualTo(2);
        assertThat(events(key)).hasSize(1);
    }

    @Test
    void the_same_key_on_two_pairs_of_accounts_at_the_same_time_moves_one_of_them_only() throws Exception {
        UUID key = UUID.randomUUID();
        UUID otherSource = account("CHECKING", 100_000L, 0L, "ACTIVE", owner);
        UUID otherPrepaid = account("PREPAID", 30_000L, 0L, "ACTIVE", owner);
        UUID otherCard = card(otherPrepaid, MAX);

        // an uncommitted row with this key: the top-up waits on the primary key, after its own look-up
        CompletableFuture<ResultActions> waiting = transaction.execute(tx -> {
            jdbc.update("""
                    INSERT INTO topups (id, card_id, account_id, source_account_id, amount_cents, currency, idempotency_key)
                    VALUES (?, ?, ?, ?, 20000, 'MAD', ?)
                    """, key, otherCard, otherPrepaid, otherSource, key.toString());
            CompletableFuture<ResultActions> call = CompletableFuture.supplyAsync(() -> {
                try {
                    return topUp(key, 20_000L);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            await(() -> !isFree(source) && blockedQueries() > 0);
            return call;
        });

        refused(waiting.get(20, TimeUnit.SECONDS), 409, "IDEMPOTENCY_CONFLICT");
        assertBalances(100_000L, 30_000L);
        assertThat(ledgerLines(key)).isZero();
        assertThat(events(key)).isEmpty();
    }

    // ── at the same time ────────────────────────────────────────────────────

    @Test
    void many_top_ups_at_the_same_time_lose_and_create_no_money() throws Exception {
        for (CompletableFuture<TopUpResponse> one : atOnce(10, i -> UUID.randomUUID(), 1_000L)) {
            one.get(20, TimeUnit.SECONDS);
        }

        assertBalances(90_000L, 40_000L);
    }

    @Test
    void two_top_ups_at_the_same_time_cannot_spend_the_same_money() throws Exception {
        int refused = 0;
        for (CompletableFuture<TopUpResponse> one : atOnce(2, i -> UUID.randomUUID(), 80_000L)) {
            try {
                one.get(20, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                assertThat(e.getCause()).hasMessageContaining("INSUFFICIENT_FUNDS");
                refused++;
            }
        }

        assertThat(refused).isEqualTo(1);
        assertBalances(20_000L, 110_000L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void the_smaller_account_id_is_always_locked_first(boolean sourceIsSmaller) throws Exception {
        UUID a = UUID.fromString("1" + UUID.randomUUID().toString().substring(1));
        UUID b = UUID.fromString("2" + UUID.randomUUID().toString().substring(1));
        UUID from = account(sourceIsSmaller ? a : b, "CHECKING", 100_000L, 0L, "ACTIVE", owner);
        UUID to = account(sourceIsSmaller ? b : a, "PREPAID", 0L, 0L, "ACTIVE", owner);
        UUID toCard = card(to, MAX);

        // the bigger one is busy: the top-up must already hold the smaller one while it waits
        CompletableFuture<TopUpResponse> waiting = transaction.execute(tx -> {
            jdbc.queryForObject("SELECT id FROM accounts WHERE id = ? FOR UPDATE", UUID.class, b);
            CompletableFuture<TopUpResponse> call = CompletableFuture.supplyAsync(() ->
                    service.topUp(owner, toCard, UUID.randomUUID(), new TopUpRequest(from, 1_000L, "MAD")));
            await(() -> !isFree(a));
            return call;
        });

        waiting.get(20, TimeUnit.SECONDS);
        assertThat(balance(from)).isEqualTo(99_000L);
        assertThat(balance(to)).isEqualTo(1_000L);
    }

    @Test
    void a_payment_reserved_while_the_top_up_waits_is_not_lost() throws Exception {
        // a payment holds the lock of the prepaid account, then reserves 100,00 (what AuthorizationService does)
        CompletableFuture<TopUpResponse> waiting = transaction.execute(tx -> {
            jdbc.queryForObject("SELECT id FROM accounts WHERE id = ? FOR UPDATE", UUID.class, prepaid);
            CompletableFuture<TopUpResponse> call = atOnce(1, i -> UUID.randomUUID(), 20_000L).get(0);
            await(() -> blockedQueries() > 0);
            jdbc.update("UPDATE accounts SET hold_cents = hold_cents + 10000, version = version + 1 WHERE id = ?",
                    prepaid);
            return call;
        });

        waiting.get(20, TimeUnit.SECONDS);
        assertBalances(80_000L, 50_000L);
        assertThat(jdbc.queryForObject("SELECT hold_cents FROM accounts WHERE id = ?", Long.class, prepaid))
                .isEqualTo(10_000L);
    }

    // ── business refusals (422) ─────────────────────────────────────────────

    @Test
    void more_than_the_available_money_is_refused_even_if_the_balance_covers_it() throws Exception {
        jdbc.update("UPDATE accounts SET hold_cents = 90000 WHERE id = ?", source);

        refused(topUp(UUID.randomUUID(), 10_001L), 422, "INSUFFICIENT_FUNDS");
        assertBalances(100_000L, 30_000L);

        topUp(UUID.randomUUID(), 10_000L)       // exactly what is available
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceAvailableMinor").value(0));
    }

    @Test
    void a_refused_top_up_leaves_no_trace_and_its_key_can_be_used_again() throws Exception {
        UUID key = UUID.randomUUID();

        refused(topUp(key, 100_001L), 422, "INSUFFICIENT_FUNDS");
        assertThat(ledgerLines(key)).isZero();
        assertThat(events(key)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topups WHERE id = ?", Integer.class, key)).isZero();

        topUp(key, 10_000L).andExpect(status().isOk());
    }

    @Test
    void the_largest_amount_is_refused_without_error() throws Exception {
        refused(topUp(UUID.randomUUID(), Long.MAX_VALUE), 422, "INSUFFICIENT_FUNDS");
    }

    @Test
    void a_closed_account_on_either_side_is_refused() throws Exception {
        jdbc.update("UPDATE accounts SET status = 'CLOSED' WHERE id = ?", prepaid);
        refused(topUp(UUID.randomUUID(), 100L), 422, "ACCOUNT_CLOSED");

        jdbc.update("UPDATE accounts SET status = 'ACTIVE' WHERE id = ?", prepaid);
        jdbc.update("UPDATE accounts SET status = 'CLOSED' WHERE id = ?", source);
        refused(topUp(UUID.randomUUID(), 100L), 422, "ACCOUNT_CLOSED");

        assertBalances(100_000L, 30_000L);
    }

    // ── refused requests ────────────────────────────────────────────────────

    @Test
    void the_card_and_the_source_must_both_belong_to_the_caller() throws Exception {
        UUID stranger = UUID.randomUUID();
        UUID strangerSource = account("CHECKING", 100_000L, 0L, "ACTIVE", stranger);
        UUID strangerCard = card(account("PREPAID", 0L, 0L, "ACTIVE", stranger), MAX);

        refused(topUp(card, strangerSource, UUID.randomUUID(), 100L), 403, "FORBIDDEN");
        refused(topUp(strangerCard, source, UUID.randomUUID(), 100L), 403, "FORBIDDEN");

        assertThat(balance(strangerSource)).isEqualTo(100_000L);
        assertBalances(100_000L, 30_000L);
    }

    @Test
    void an_unknown_card_or_source_account_is_404() throws Exception {
        refused(topUp(UUID.randomUUID(), source, UUID.randomUUID(), 100L), 404, "NOT_FOUND");
        refused(topUp(card, UUID.randomUUID(), UUID.randomUUID(), 100L), 404, "NOT_FOUND");
        refused(topUp(card(UUID.randomUUID(), MAX), source, UUID.randomUUID(), 100L), 404, "NOT_FOUND");
    }

    @Test
    void only_a_current_account_can_pay_and_only_a_prepaid_card_can_receive() throws Exception {
        UUID otherPrepaid = account("PREPAID", 50_000L, 0L, "ACTIVE", owner);
        UUID classicCard = card(account("CHECKING", 0L, 0L, "ACTIVE", owner), MAX);

        refused(topUp(card, otherPrepaid, UUID.randomUUID(), 100L), 400, "VALIDATION_ERROR");
        refused(topUp(card, prepaid, UUID.randomUUID(), 100L), 400, "VALIDATION_ERROR");   // from itself
        refused(topUp(classicCard, source, UUID.randomUUID(), 100L), 400, "VALIDATION_ERROR");

        assertBalances(100_000L, 30_000L);
        assertThat(balance(otherPrepaid)).isEqualTo(50_000L);
    }

    @Test
    void an_invalid_body_is_400_and_names_the_field() throws Exception {
        refused(topUp(UUID.randomUUID(), 0L), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        refused(topUp(UUID.randomUUID(), -100L), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.amountMinor").exists());
        refused(send(owner.toString(), UUID.randomUUID().toString(), "{}"), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.amountMinor").exists())
                .andExpect(jsonPath("$.errors.sourceAccountId").exists())
                .andExpect(jsonPath("$.errors.currency").exists());
        refused(send(owner.toString(), UUID.randomUUID().toString(),
                body(source, 100L).replace("MAD", "EUR")), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors.currency").exists());

        assertBalances(100_000L, 30_000L);
    }

    @Test
    void without_x_user_id_it_is_401() throws Exception {
        refused(send(null, UUID.randomUUID().toString(), body(source, 100L)), 401, "UNAUTHENTICATED");

        assertBalances(100_000L, 30_000L);
    }

    @Test
    void a_missing_idempotency_key_or_one_that_is_not_a_uuid_is_400() throws Exception {
        refused(send(owner.toString(), null, body(source, 100L)), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Idempotency-Key")));
        refused(send(owner.toString(), "pas-un-uuid", body(source, 100L)), 400, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Idempotency-Key")));

        assertBalances(100_000L, 30_000L);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions topUp(UUID key, long amountMinor) throws Exception {
        return topUp(card, source, key, amountMinor);
    }

    private ResultActions topUp(UUID toCard, UUID from, UUID key, long amountMinor) throws Exception {
        return topUpAs(owner, toCard, from, key, amountMinor);
    }

    private ResultActions topUpAs(UUID user, UUID toCard, UUID from, UUID key, long amountMinor) throws Exception {
        return mvc.perform(post("/api/issuer/prepaid/{cardId}/topup", toCard)
                .contentType(MediaType.APPLICATION_JSON)
                .header(AccountController.USER_ID, user.toString())
                .header(AccountController.IDEMPOTENCY_KEY, key.toString())
                .content(body(from, amountMinor)));
    }

    private ResultActions send(String user, String key, String json) throws Exception {
        var request = post("/api/issuer/prepaid/{cardId}/topup", card)
                .contentType(MediaType.APPLICATION_JSON).content(json);
        if (user != null) {
            request.header(AccountController.USER_ID, user);
        }
        if (key != null) {
            request.header(AccountController.IDEMPOTENCY_KEY, key);
        }
        return mvc.perform(request);
    }

    private static ResultActions refused(ResultActions result, int httpStatus, String code) throws Exception {
        return result.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value(code));
    }

    private static String body(UUID from, long amountMinor) {
        return "{\"sourceAccountId\":\"" + from + "\",\"amountMinor\":" + amountMinor + ",\"currency\":\"MAD\"}";
    }

    private List<CompletableFuture<TopUpResponse>> atOnce(int count, java.util.function.IntFunction<UUID> key,
                                                          long amountMinor) {
        return java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> CompletableFuture.supplyAsync(() ->
                        service.topUp(owner, card, key.apply(i), new TopUpRequest(source, amountMinor, "MAD"))))
                .toList();
    }

    /** Can another connection lock this account right now? Asked from a thread outside the current transaction. */
    private boolean isFree(UUID account) {
        return CompletableFuture.supplyAsync(() -> !jdbc.queryForList(
                "SELECT id FROM accounts WHERE id = ? FOR UPDATE SKIP LOCKED", account).isEmpty()).join();
    }

    /** Queries waiting for a lock in this database. */
    private int blockedQueries() {
        return CompletableFuture.supplyAsync(() -> jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock'
                """, Integer.class)).join();
    }

    private static void await(java.util.function.BooleanSupplier condition) {
        Instant limit = Instant.now().plusSeconds(8);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("the expected lock was never seen").isBefore(limit);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private UUID account(String type, long balanceCents, long holdCents, String status, UUID user) {
        return account(UUID.randomUUID(), type, balanceCents, holdCents, status, user);
    }

    private UUID account(UUID id, String type, long balanceCents, long holdCents, String status, UUID user) {
        jdbc.update("""
                INSERT INTO accounts (id, account_type, balance_cents, hold_cents, status, owner_user_id, agent_id)
                VALUES (?, ?, ?, ?, ?, ?, gen_random_uuid())
                """, id, type, balanceCents, holdCents, status, user);
        return id;
    }

    private UUID card(UUID account, Long maxBalanceCents) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                            max_balance_cents, sequence)
                VALUES (?, ?, 50000, 200000, ?, 0)
                """, id, account, maxBalanceCents);
        return id;
    }

    private void assertBalances(long sourceCents, long prepaidCents) {
        assertThat(balance(source)).as("current account").isEqualTo(sourceCents);
        assertThat(balance(prepaid)).as("prepaid account").isEqualTo(prepaidCents);
    }

    private long balance(UUID account) {
        return jdbc.queryForObject("SELECT balance_cents FROM accounts WHERE id = ?", Long.class, account);
    }

    private int ledgerLines(UUID key) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE operation_id = ?", Integer.class, key);
    }

    private List<JsonNode> events(UUID key) {
        return jdbc.queryForList("SELECT payload::text FROM outbox_events WHERE payload->>'operationId' = ?",
                String.class, key.toString()).stream().map(this::read).toList();
    }

    private JsonNode read(String payload) {
        try {
            return json.readTree(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
