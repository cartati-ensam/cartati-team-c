package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.service.IssuerOperationService.IssuerOperation;
import com.cartati.issuer.authorization.service.IssuerOperationService.Kind;

/** What the reconciliation sees of the ledger (CFL-116), on a real PostgreSQL. Rolled back after each test. */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Transactional
class IssuerOperationServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDate DAY = LocalDate.of(2027, 1, 15);
    private static final Instant NOON = Instant.parse("2027-01-15T12:00:00Z");

    @Autowired IssuerOperationService operations;
    @Autowired JdbcTemplate jdbc;

    private UUID account;

    @BeforeEach
    void anAccount() {
        account = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
    }

    @Test
    void payments_and_refunds_of_the_day_are_returned() {
        UUID payment = UUID.randomUUID();
        UUID refund = UUID.randomUUID();
        entry(payment, payment, "DEBIT", 15_000, NOON);
        entry(payment, refund, "REFUND", 4_000, NOON);

        assertThat(operations.findByDayOrOperationIds(DAY, List.of())).containsExactlyInAnyOrder(
                new IssuerOperation(payment, payment, Kind.PAYMENT, 15_000),
                new IssuerOperation(payment, refund, Kind.REFUND, 4_000));
    }

    @Test
    void a_reversed_payment_and_a_topup_are_left_out() {
        UUID reversed = UUID.randomUUID();
        entry(reversed, reversed, "DEBIT", 15_000, NOON);
        entry(reversed, reversed, "REVERSAL", 15_000, NOON);
        entry(null, UUID.randomUUID(), "TOPUP", 5_000, NOON);

        assertThat(operations.findByDayOrOperationIds(DAY, List.of(reversed))).isEmpty();
    }

    @Test
    void a_settled_payment_has_its_captured_amount_and_stays_on_the_day_it_was_approved() {   // CFL-159
        UUID whole = UUID.randomUUID();
        UUID partial = UUID.randomUUID();
        Instant nextDay = NOON.plusSeconds(86_400);
        entry(whole, whole, "DEBIT", 15_000, NOON);
        entry(whole, whole, "CAPTURE", 15_000, nextDay);
        entry(partial, partial, "DEBIT", 20_000, NOON);
        entry(partial, partial, "CAPTURE", 15_000, nextDay);
        entry(partial, partial, "RELEASE", 5_000, nextDay);

        assertThat(operations.findByDayOrOperationIds(DAY, List.of())).containsExactlyInAnyOrder(
                new IssuerOperation(whole, whole, Kind.PAYMENT, 15_000),
                new IssuerOperation(partial, partial, Kind.PAYMENT, 15_000));
        assertThat(operations.findByDayOrOperationIds(DAY.plusDays(1), List.of())).isEmpty();
    }

    @Test
    void a_payment_released_because_never_captured_is_left_out() {   // CFL-159
        UUID released = UUID.randomUUID();
        entry(released, released, "DEBIT", 15_000, NOON);
        entry(released, released, "RELEASE", 15_000, NOON);

        assertThat(operations.findByDayOrOperationIds(DAY, List.of(released))).isEmpty();
    }

    @Test
    void the_day_is_a_utc_day_from_midnight_to_midnight() {
        UUID first = UUID.randomUUID();
        UUID last = UUID.randomUUID();
        UUID before = UUID.randomUUID();
        UUID after = UUID.randomUUID();
        entry(first, first, "DEBIT", 100, Instant.parse("2027-01-15T00:00:00Z"));
        entry(last, last, "DEBIT", 100, Instant.parse("2027-01-15T23:59:59.999Z"));
        entry(before, before, "DEBIT", 100, Instant.parse("2027-01-14T23:59:59.999Z"));
        entry(after, after, "DEBIT", 100, Instant.parse("2027-01-16T00:00:00Z"));

        assertThat(operations.findByDayOrOperationIds(DAY, List.of()))
                .extracting(IssuerOperation::operationId).containsExactlyInAnyOrder(first, last);
    }

    @Test
    void an_asked_operation_is_found_on_any_day_and_returned_once() {
        UUID dayBefore = UUID.randomUUID();
        UUID today = UUID.randomUUID();
        entry(dayBefore, dayBefore, "DEBIT", 100, Instant.parse("2027-01-14T23:59:00Z"));
        entry(today, today, "DEBIT", 200, NOON);

        assertThat(operations.findByDayOrOperationIds(DAY, List.of(dayBefore, today, UUID.randomUUID())))
                .extracting(IssuerOperation::operationId).containsExactlyInAnyOrder(dayBefore, today);
    }

    private void entry(UUID transactionId, UUID operationId, String type, long amountCents, Instant at) {
        jdbc.update("""
                INSERT INTO ledger_entries (account_id, transaction_id, operation_id, entry_type, amount_cents, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, account, transactionId, operationId, type, amountCents, at.atOffset(ZoneOffset.UTC));
    }
}
