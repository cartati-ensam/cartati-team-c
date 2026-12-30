package com.cartati.issuer.authorization.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AccountType;
import com.cartati.issuer.authorization.dto.AccountResponse;
import com.cartati.issuer.authorization.dto.CreateAccountRequest;
import com.cartati.issuer.authorization.service.AccountService;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * The accounts API of CFL-75, called like the gateway would (X-User-Id set from the JWT):
 * real JSON, real PostgreSQL.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
@Import(TestBeans.class)
class AccountControllerTest {

    private static final String ACCOUNTS = "/api/issuer/accounts";
    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accountService;

    private final UUID agent = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();

    // ── POST /api/issuer/accounts ───────────────────────────────────────────

    @Test
    void an_agent_opens_an_empty_account_for_a_cardholder() throws Exception {
        String key = UUID.randomUUID().toString();

        MvcResult result = open(agent, key, body(owner, "CHECKING", "MAD"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.type").value("CHECKING"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.balanceMinor").value(0))
                .andExpect(jsonPath("$.holdMinor").value(0))
                .andExpect(jsonPath("$.availableMinor").value(0))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.ownerUserId").doesNotExist())
                .andExpect(jsonPath("$.agentId").doesNotExist())
                .andReturn();

        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
        assertThat(result.getResponse().getHeader("Location")).isEqualTo(ACCOUNTS + "/" + id);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT owner_user_id, agent_id, account_type, currency, status, idempotency_key FROM accounts WHERE id = ?",
                id);
        assertThat(row)
                .containsEntry("owner_user_id", owner)
                .containsEntry("agent_id", agent)
                .containsEntry("account_type", "CHECKING")
                .containsEntry("currency", "MAD")
                .containsEntry("status", "ACTIVE")
                .containsEntry("idempotency_key", key);
    }

    @Test
    void a_prepaid_account_can_be_opened_and_the_currency_defaults_to_mad() throws Exception {
        open(agent, UUID.randomUUID().toString(), "{\"ownerUserId\":\"" + owner + "\",\"type\":\"PREPAID\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("PREPAID"))
                .andExpect(jsonPath("$.currency").value("MAD"));
    }

    @Test
    void the_same_opening_retried_gives_the_same_account() throws Exception {
        String key = UUID.randomUUID().toString();

        String first = open(agent, key, body(owner, "CHECKING", "MAD"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = open(agent, key, body(owner, "CHECKING", "MAD"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(accountsWithKey(key)).isEqualTo(1);
    }

    @Test
    void the_same_key_with_another_cardholder_is_a_conflict() throws Exception {
        String key = UUID.randomUUID().toString();
        open(agent, key, body(owner, "CHECKING", "MAD")).andExpect(status().isCreated());

        open(agent, key, body(UUID.randomUUID(), "CHECKING", "MAD"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(accountsWithKey(key)).isEqualTo(1);
    }

    @Test
    void the_same_key_with_another_type_is_a_conflict() throws Exception {
        String key = UUID.randomUUID().toString();
        open(agent, key, body(owner, "CHECKING", "MAD")).andExpect(status().isCreated());

        open(agent, key, body(owner, "PREPAID", "MAD")).andExpect(status().isConflict());
    }

    @Test
    void the_same_opening_sent_twice_at_the_same_time_creates_one_account() throws Exception {
        String key = UUID.randomUUID().toString();
        CreateAccountRequest request = new CreateAccountRequest(owner, AccountType.CHECKING, "MAD");

        CompletableFuture<AccountResponse> first =
                CompletableFuture.supplyAsync(() -> accountService.open(agent, key, request));
        CompletableFuture<AccountResponse> second =
                CompletableFuture.supplyAsync(() -> accountService.open(agent, key, request));

        assertThat(second.get(10, TimeUnit.SECONDS).id()).isEqualTo(first.get(10, TimeUnit.SECONDS).id());
        assertThat(accountsWithKey(key)).isEqualTo(1);
    }

    @Test
    void opening_without_x_user_id_is_401() throws Exception {
        mvc.perform(post(ACCOUNTS).contentType(MediaType.APPLICATION_JSON)
                        .header(AccountController.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        .content(body(owner, "CHECKING", "MAD")))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void opening_without_idempotency_key_is_400() throws Exception {
        mvc.perform(post(ACCOUNTS).contentType(MediaType.APPLICATION_JSON)
                        .header(AccountController.USER_ID, agent.toString())
                        .content(body(owner, "CHECKING", "MAD")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Idempotency-Key")));
    }

    @Test
    void an_idempotency_key_longer_than_64_characters_is_400() throws Exception {
        open(agent, "k".repeat(65), body(owner, "CHECKING", "MAD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void opening_without_owner_is_400() throws Exception {
        open(agent, UUID.randomUUID().toString(), "{\"type\":\"CHECKING\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.ownerUserId").exists());
    }

    @Test
    void an_unknown_type_is_400() throws Exception {
        open(agent, UUID.randomUUID().toString(), "{\"ownerUserId\":\"" + owner + "\",\"type\":\"SAVINGS\"}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void another_currency_than_mad_is_400() throws Exception {
        open(agent, UUID.randomUUID().toString(), body(owner, "CHECKING", "EUR"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currency").exists());
    }

    // ── GET /api/issuer/accounts/{accountId} ────────────────────────────────

    @Test
    void the_owner_reads_balance_hold_and_available() throws Exception {
        UUID account = insertAccount(owner, 1_000_000L, 45_000L);

        read(account, owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(account.toString()))
                .andExpect(jsonPath("$.type").value("CHECKING"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.balanceMinor").value(1_000_000))
                .andExpect(jsonPath("$.holdMinor").value(45_000))
                .andExpect(jsonPath("$.availableMinor").value(955_000))
                .andExpect(jsonPath("$.currency").value("MAD"));
    }

    @Test
    void another_user_cannot_read_the_account() throws Exception {
        UUID account = insertAccount(owner, 1_000_000L, 0L);

        read(account, UUID.randomUUID())
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.balanceMinor").doesNotExist());
    }

    @Test
    void even_the_agent_who_opened_it_cannot_read_it_as_a_client() throws Exception {
        UUID account = insertAccount(owner, 1_000L, 0L);

        read(account, agentOf(account)).andExpect(status().isForbidden());
    }

    @Test
    void an_unknown_account_is_404() throws Exception {
        read(UUID.randomUUID(), owner)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void reading_without_x_user_id_is_401() throws Exception {
        mvc.perform(get(ACCOUNTS + "/" + insertAccount(owner, 0L, 0L)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void an_account_id_that_is_not_a_uuid_is_400() throws Exception {
        mvc.perform(get(ACCOUNTS + "/not-a-uuid").header(AccountController.USER_ID, owner.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void an_opened_account_is_read_by_its_owner() throws Exception {
        String json = open(agent, UUID.randomUUID().toString(), body(owner, "CHECKING", "MAD"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(json, "$.id"));

        read(id, owner).andExpect(status().isOk()).andExpect(jsonPath("$.availableMinor").value(0));
        read(id, agent).andExpect(status().isForbidden());
    }

    // ── GET /api/issuer/accounts?ownerUserId= (client file of the agency) ───

    @Test
    void an_agent_or_an_admin_lists_the_accounts_of_a_client_only() throws Exception {
        UUID first = insertAccount(owner, 500_000L, 129_900L);
        UUID second = insertAccount(owner, 0L, 0L);
        insertAccount(UUID.randomUUID(), 7_000L, 0L);   // another client's

        for (String role : new String[] {"AGENT", "ADMIN"}) {
            list(owner, role)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[0].id").value(first.toString()))   // oldest first
                    .andExpect(jsonPath("$[0].balanceMinor").value(500_000))
                    .andExpect(jsonPath("$[0].holdMinor").value(129_900))
                    .andExpect(jsonPath("$[1].id").value(second.toString()));
        }
    }

    @Test
    void a_client_without_account_gives_an_empty_list() throws Exception {
        list(UUID.randomUUID(), "AGENT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void only_the_staff_lists_accounts() throws Exception {
        insertAccount(owner, 1_000L, 0L);

        for (String role : new String[] {"CLIENT", "MERCHANT", "ENSEIGNANT", ""}) {
            list(owner, role)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mvc.perform(get(ACCOUNTS).param("ownerUserId", owner.toString())
                        .header(AccountController.USER_ID, owner.toString()))   // no role at all, own accounts
                .andExpect(status().isForbidden());
    }

    @Test
    void listing_without_x_user_id_is_401_and_without_owner_is_400() throws Exception {
        mvc.perform(get(ACCOUNTS).param("ownerUserId", owner.toString()).header(AccountController.USER_ROLES, "AGENT"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(ACCOUNTS).header(AccountController.USER_ID, agent.toString())
                        .header(AccountController.USER_ROLES, "AGENT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions open(UUID agentId, String key, String json) throws Exception {
        MockHttpServletRequestBuilder request = post(ACCOUNTS).contentType(MediaType.APPLICATION_JSON)
                .header(AccountController.USER_ID, agentId.toString())
                .header(AccountController.IDEMPOTENCY_KEY, key)
                .content(json);
        return mvc.perform(request);
    }

    private ResultActions list(UUID ownerUserId, String roles) throws Exception {
        return mvc.perform(get(ACCOUNTS).param("ownerUserId", ownerUserId.toString())
                .header(AccountController.USER_ID, agent.toString())
                .header(AccountController.USER_ROLES, roles));
    }

    private ResultActions read(UUID account, UUID userId) throws Exception {
        return mvc.perform(get(ACCOUNTS + "/" + account).header(AccountController.USER_ID, userId.toString()));
    }

    private static String body(UUID ownerUserId, String type, String currency) {
        return "{\"ownerUserId\":\"" + ownerUserId + "\",\"type\":\"" + type + "\",\"currency\":\"" + currency + "\"}";
    }

    private UUID insertAccount(UUID ownerUserId, long balance, long hold) {
        return jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, hold_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', ?, ?, ?, gen_random_uuid()) RETURNING id
                """, UUID.class, balance, hold, ownerUserId);
    }

    private UUID agentOf(UUID account) {
        return jdbc.queryForObject("SELECT agent_id FROM accounts WHERE id = ?", UUID.class, account);
    }

    private int accountsWithKey(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM accounts WHERE idempotency_key = ?", Integer.class, key);
    }
}
