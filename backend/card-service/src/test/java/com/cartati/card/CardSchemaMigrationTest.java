package com.cartati.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks the Flyway V2 migration of card_db on a real PostgreSQL (CFL-37):
 * every table exists and the constraints that protect the data really work.
 * Each test runs in a transaction that is rolled back, so tests don't see each other's rows.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Transactional
class CardSchemaMigrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void v2_is_applied() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void all_tables_exist() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class);
        assertThat(tables).contains(
                "card_holders", "cards", "card_limits", "virtual_cards", "prepaid_cards",
                "wallet_provisions", "card_status_history", "card_transactions",
                "outbox_events", "processed_events", "holder_ecodes", "card_detail_views");
    }

    @Test
    void a_valid_card_is_accepted() {
        UUID cardId = insertCard(insertHolder(), HASH_A, "ACTIVE");
        jdbc.update("INSERT INTO card_limits (card_id, daily_limit_cents, monthly_limit_cents) VALUES (?, ?, ?)",
                cardId, 500_000L, 2_000_000L);

        Long version = jdbc.queryForObject("SELECT version FROM cards WHERE id = ?", Long.class, cardId);
        assertThat(version).isZero();
    }

    @Test
    void the_same_card_number_cannot_be_stored_twice() {
        UUID holder = insertHolder();
        insertCard(holder, HASH_A, "ACTIVE");

        assertThatThrownBy(() -> insertCard(holder, HASH_A, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_unknown_card_status_is_refused() {
        UUID holder = insertHolder();

        assertThatThrownBy(() -> insertCard(holder, HASH_B, "STOLEN"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_negative_limit_is_refused() {
        UUID cardId = insertCard(insertHolder(), HASH_A, "ACTIVE");

        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO card_limits (card_id, daily_limit_cents, monthly_limit_cents) VALUES (?, ?, ?)",
                cardId, -1L, 2_000_000L))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_operation_is_recorded_once() {
        UUID cardId = insertCard(insertHolder(), HASH_A, "ACTIVE");
        UUID transactionId = UUID.randomUUID();
        insertOperation(transactionId, cardId);

        // card.operation.recorded delivered twice by RabbitMQ: the second insert must fail
        assertThatThrownBy(() -> insertOperation(transactionId, cardId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID insertHolder() {
        return jdbc.queryForObject("INSERT INTO card_holders (user_id) VALUES (?) RETURNING id",
                UUID.class, UUID.randomUUID());
    }

    private UUID insertCard(UUID holderId, String panHash, String status) {
        return jdbc.queryForObject("""
                INSERT INTO cards (holder_id, product_type, pan_encrypted, pan_masked, pan_hash, cvv_hmac,
                                   expiry_month, expiry_year, status, account_id)
                VALUES (?, 'CLASSIC', ?, '497010******1234', ?, ?, 12, 2029, ?, ?)
                RETURNING id
                """, UUID.class,
                holderId, new byte[] {1, 2, 3}, panHash, "c".repeat(64), status, UUID.randomUUID());
    }

    private void insertOperation(UUID transactionId, UUID cardId) {
        jdbc.update("""
                INSERT INTO card_transactions (operation_id, type, transaction_id, card_id, amount_cents, status, occurred_at)
                VALUES (?, 'AUTHORIZATION', ?, ?, 15000, 'AUTORISEE', now())
                """, transactionId, transactionId, cardId);
    }
}
