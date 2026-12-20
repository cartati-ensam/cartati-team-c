package com.cartati.issuer;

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
 * Checks the Flyway V2 migration of issuer_db on a real PostgreSQL (CFL-36):
 * every table exists and the constraints that protect the money really work.
 * Each test runs in a transaction that is rolled back, so tests don't see each other's rows.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Transactional
class IssuerSchemaMigrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void v2_is_applied() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void v3_is_applied() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '3' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void v4_is_applied() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '4' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void v5_is_applied_and_the_encrypted_code_can_be_wiped() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '5' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT is_nullable FROM information_schema.columns
                WHERE table_name = 'otp_challenges' AND column_name = 'code_encrypted'
                """, String.class)).isEqualTo("YES");
    }

    @Test
    void v6_is_applied_and_the_ledger_accepts_a_deposit() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '6' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
        UUID account = insertAccount("CHECKING", 0L);

        jdbc.update("""
                INSERT INTO ledger_entries (account_id, operation_id, entry_type, amount_cents)
                VALUES (?, gen_random_uuid(), 'DEPOSIT', 100)
                """, account);
    }

    @Test
    void the_ledger_still_refuses_an_unknown_type() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO ledger_entries (account_id, operation_id, entry_type, amount_cents)
                VALUES (?, gen_random_uuid(), 'GIFT', 100)
                """, account)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_deposit_needs_its_agent() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO deposits (id, account_id, amount_cents, currency, idempotency_key)
                VALUES (gen_random_uuid(), ?, 100, 'MAD', ?)
                """, account, UUID.randomUUID().toString())).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_deposit_is_always_positive() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO deposits (id, account_id, amount_cents, currency, created_by, idempotency_key)
                VALUES (gen_random_uuid(), ?, 0, 'MAD', gen_random_uuid(), ?)
                """, account, UUID.randomUUID().toString())).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void two_deposits_cannot_share_an_idempotency_key() {
        UUID account = insertAccount("CHECKING", 0L);
        String key = UUID.randomUUID().toString();
        String insert = """
                INSERT INTO deposits (id, account_id, amount_cents, currency, created_by, idempotency_key)
                VALUES (gen_random_uuid(), ?, 100, 'MAD', gen_random_uuid(), ?)
                """;
        jdbc.update(insert, account, key);

        assertThatThrownBy(() -> jdbc.update(insert, account, key))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_account_needs_an_owner() {
        // one failing statement per test: after an error PostgreSQL refuses the rest of the transaction
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO accounts (account_type, agent_id) VALUES ('CHECKING', gen_random_uuid())"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_account_needs_the_agent_who_opened_it() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO accounts (account_type, owner_user_id) VALUES ('CHECKING', gen_random_uuid())"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_new_account_is_active_and_in_mad() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThat(jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, account))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT currency FROM accounts WHERE id = ?", String.class, account))
                .isEqualTo("MAD");
    }

    @Test
    void an_account_status_is_active_or_closed() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_opening_key_creates_one_account() {
        String insert = """
                INSERT INTO accounts (account_type, owner_user_id, agent_id, idempotency_key)
                VALUES ('CHECKING', gen_random_uuid(), gen_random_uuid(), 'opening-1')
                """;
        jdbc.update(insert);

        assertThatThrownBy(() -> jdbc.update(insert)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_unknown_card_and_a_wrong_cvv_can_be_recorded() {
        // CFL-74: card-service answers UNKNOWN_CARD / CVV_MISMATCH, the issuer stores the true reason
        for (String code : List.of("CARTE_INCONNUE", "CVV_INVALIDE")) {
            jdbc.update("""
                    INSERT INTO authorizations (transaction_id, amount_cents, status, refusal_code)
                    VALUES (?, 15000, 'REFUSEE', ?)
                    """, UUID.randomUUID(), code);
        }
        Integer refused = jdbc.queryForObject(
                "SELECT count(*) FROM authorizations WHERE refusal_code IN ('CARTE_INCONNUE', 'CVV_INVALIDE')",
                Integer.class);
        assertThat(refused).isEqualTo(2);
    }

    @Test
    void a_refusal_code_outside_common_yaml_is_refused() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO authorizations (transaction_id, amount_cents, status, refusal_code)
                VALUES (?, 15000, 'REFUSEE', 'CODE_INVENTE')
                """, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void all_tables_exist() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class);
        assertThat(tables).contains(
                "accounts", "authorizations", "ledger_entries", "otp_challenges", "daily_spend",
                "topups", "card_snapshots", "processed_events", "outbox_events");
    }

    @Test
    void a_prepaid_account_cannot_go_below_zero() {
        UUID account = insertAccount("PREPAID", 1_000L);

        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET balance_cents = -1 WHERE id = ?", account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** CFL-122, V8. One refusal per test: after an error, PostgreSQL refuses everything in the transaction. */
    @Test
    void a_prepaid_account_cannot_reserve_more_than_its_balance() {
        UUID account = insertAccount("PREPAID", 1_000L);
        jdbc.update("UPDATE accounts SET hold_cents = 1000 WHERE id = ?", account);   // all of it: accepted

        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET hold_cents = 1001 WHERE id = ?", account))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_accounts_prepaid_hold_within_balance");
    }

    @Test
    void the_reserved_money_of_a_prepaid_account_cannot_leave_it() {
        UUID account = insertAccount("PREPAID", 1_000L);
        jdbc.update("UPDATE accounts SET hold_cents = 1000 WHERE id = ?", account);

        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET balance_cents = 999 WHERE id = ?", account))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_accounts_prepaid_hold_within_balance");
    }

    @Test
    void a_capture_lowers_the_balance_and_the_hold_of_a_prepaid_account_together() {
        UUID account = insertAccount("PREPAID", 1_000L);
        jdbc.update("UPDATE accounts SET hold_cents = 1000 WHERE id = ?", account);

        assertThat(jdbc.update("UPDATE accounts SET balance_cents = 0, hold_cents = 0 WHERE id = ?", account))
                .isEqualTo(1);
    }

    @Test
    void the_same_transaction_is_authorized_once() {
        UUID account = insertAccount("CHECKING", 100_000L);
        UUID transactionId = UUID.randomUUID();
        insertApproved(transactionId, account);

        // the switch sends the same transactionId twice: the second insert must fail
        assertThatThrownBy(() -> insertApproved(transactionId, account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_debit_is_written_once_in_the_ledger() {
        UUID account = insertAccount("CHECKING", 100_000L);
        UUID transactionId = UUID.randomUUID();
        insertLedger(account, transactionId, "DEBIT");

        assertThatThrownBy(() -> insertLedger(account, transactionId, "DEBIT"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_debit_and_its_reversal_share_the_operation_id() {
        UUID account = insertAccount("CHECKING", 100_000L);
        UUID transactionId = UUID.randomUUID();
        insertLedger(account, transactionId, "DEBIT");
        insertLedger(account, transactionId, "REVERSAL");

        Integer entries = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE operation_id = ?", Integer.class, transactionId);
        assertThat(entries).isEqualTo(2);
    }

    @Test
    void a_refusal_needs_a_refusal_code() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, amount_cents, status)
                VALUES (?, ?, 15000, 'REFUSEE')
                """, UUID.randomUUID(), account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_approved_payment_needs_its_authorization_code() {
        UUID account = insertAccount("CHECKING", 100_000L);

        // without the code, a duplicate request could not get the same answer back
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, amount_cents, status)
                VALUES (?, ?, 15000, 'AUTORISEE')
                """, UUID.randomUUID(), account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_full_card_number_cannot_be_stored() {
        // pan_masked accepts only the masked form: a full PAN is refused
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO authorizations (transaction_id, amount_cents, pan_masked, status)
                VALUES (?, 15000, '4970101234561234', 'OTP_REQUIRED')
                """, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_card_snapshot_keeps_the_event_sequence() {
        UUID cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 500000, 2000000, 3)
                """, cardId, UUID.randomUUID());

        Long sequence = jdbc.queryForObject("SELECT sequence FROM card_snapshots WHERE card_id = ?", Long.class, cardId);
        assertThat(sequence).isEqualTo(3L);

        assertThatThrownBy(() -> jdbc.update("UPDATE card_snapshots SET sequence = -1 WHERE card_id = ?", cardId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_reversal_can_arrive_before_its_authorization() {
        UUID transactionId = UUID.randomUUID();
        // the reversal is remembered without account nor amount...
        jdbc.update("INSERT INTO authorizations (transaction_id, status) VALUES (?, 'ANNULEE')", transactionId);

        // ...so the late authorization with the same transactionId cannot be inserted
        UUID account = insertAccount("CHECKING", 100_000L);
        assertThatThrownBy(() -> insertApproved(transactionId, account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void an_otp_allows_at_most_three_attempts() {
        UUID transactionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO authorizations (transaction_id, amount_cents, status, otp_required)
                VALUES (?, 15000, 'OTP_REQUIRED', TRUE)
                """, transactionId);
        UUID otp = jdbc.queryForObject("""
                INSERT INTO otp_challenges (transaction_id, code_hash, expires_at)
                VALUES (?, ?, now() + interval '5 minutes') RETURNING id
                """, UUID.class, transactionId, "h".repeat(64));

        jdbc.update("UPDATE otp_challenges SET attempts = 3 WHERE id = ?", otp);
        assertThatThrownBy(() -> jdbc.update("UPDATE otp_challenges SET attempts = 4 WHERE id = ?", otp))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void a_ledger_amount_is_always_positive() {
        UUID account = insertAccount("CHECKING", 0L);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO ledger_entries (account_id, operation_id, entry_type, amount_cents)
                VALUES (?, ?, 'TOPUP', -5)
                """, account, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_topup_is_credited_once() {
        UUID account = insertAccount("PREPAID", 0L);
        UUID card = UUID.randomUUID();
        insertTopup(card, account, "topup-key-1");

        assertThatThrownBy(() -> insertTopup(card, account, "topup-key-1"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void the_same_event_is_processed_once() {
        UUID eventId = UUID.randomUUID();
        jdbc.update("INSERT INTO processed_events (event_id) VALUES (?)", eventId);

        // RabbitMQ delivers card.status.changed twice: the second insert must fail
        assertThatThrownBy(() -> jdbc.update("INSERT INTO processed_events (event_id) VALUES (?)", eventId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID insertAccount(String type, long balanceCents) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id) VALUES (?, ?, gen_random_uuid(), gen_random_uuid()) RETURNING id",
                UUID.class, type, balanceCents);
    }

    private void insertApproved(UUID transactionId, UUID accountId) {
        jdbc.update("""
                INSERT INTO authorizations (transaction_id, account_id, card_id, amount_cents, currency,
                                            merchant_id, pan_masked, status, authorization_code)
                VALUES (?, ?, ?, 15000, 'MAD', 'M-001', '497010******1234', 'AUTORISEE', 'A1B2C3')
                """, transactionId, accountId, UUID.randomUUID());
    }

    private void insertLedger(UUID accountId, UUID transactionId, String type) {
        jdbc.update("""
                INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents)
                VALUES (?, ?, ?, ?, 15000)
                """, accountId, transactionId, transactionId, type);
    }

    private void insertTopup(UUID cardId, UUID accountId, String key) {
        jdbc.update("""
                INSERT INTO topups (card_id, account_id, source_account_id, amount_cents, currency, idempotency_key)
                VALUES (?, ?, ?, 5000, 'MAD', ?)
                """, cardId, accountId, insertAccount("CHECKING", 100_000L), key);
    }
}
