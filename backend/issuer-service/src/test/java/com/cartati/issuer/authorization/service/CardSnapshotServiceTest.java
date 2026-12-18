package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.exception.InvalidEventException;
import com.cartati.issuer.authorization.messaging.CardStatusChangedEvent;
import com.cartati.issuer.authorization.service.CardSnapshotService.Outcome;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * card.status.changed applied to card_snapshots (CFL-157), on a real PostgreSQL, without RabbitMQ:
 * duplicates, order of the messages, invalid messages.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false"
})
@Testcontainers
@Import(TestBeans.class)
class CardSnapshotServiceTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired CardSnapshotService service;
    @Autowired JdbcTemplate jdbc;

    private final UUID cardId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    @Test
    void a_new_card_gets_its_limits() {
        assertThat(service.apply(event(1, 500_000L, 2_000_000L))).isEqualTo(Outcome.APPLIED);

        assertThat(snapshot())
                .containsEntry("account_id", accountId)
                .containsEntry("daily_limit_cents", 500_000L)
                .containsEntry("monthly_limit_cents", 2_000_000L)
                .containsEntry("sequence", 1L);
        assertThat(snapshot().get("max_balance_cents")).isNull();
    }

    @Test
    void newer_limits_replace_the_old_ones() {
        service.apply(event(1, 500_000L, 2_000_000L));

        assertThat(service.apply(event(2, 100_000L, 900_000L))).isEqualTo(Outcome.APPLIED);

        assertThat(snapshot())
                .containsEntry("daily_limit_cents", 100_000L)
                .containsEntry("monthly_limit_cents", 900_000L)
                .containsEntry("sequence", 2L);
    }

    @Test
    void an_older_message_arriving_late_changes_nothing() {
        service.apply(event(5, 100_000L, 900_000L));

        assertThat(service.apply(event(3, 999_999L, 9_999_999L))).isEqualTo(Outcome.OUTDATED);

        assertThat(snapshot())
                .containsEntry("daily_limit_cents", 100_000L)
                .containsEntry("sequence", 5L);
    }

    @Test
    void the_same_sequence_twice_changes_nothing() {
        service.apply(event(4, 100_000L, 900_000L));

        assertThat(service.apply(event(4, 999_999L, 9_999_999L))).isEqualTo(Outcome.OUTDATED);
        assertThat(snapshot()).containsEntry("daily_limit_cents", 100_000L);
    }

    @Test
    void the_same_message_delivered_twice_is_applied_once() {
        CardStatusChangedEvent first = event(1, 500_000L, 2_000_000L);
        service.apply(first);
        // a newer message, then the first one again (RabbitMQ delivers "at least once")
        service.apply(event(2, 100_000L, 900_000L));

        assertThat(service.apply(first)).isEqualTo(Outcome.DUPLICATE);
        assertThat(snapshot()).containsEntry("sequence", 2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, first.eventId())).isEqualTo(1);
    }

    @Test
    void a_prepaid_card_keeps_its_maximum_balance() {
        CardStatusChangedEvent prepaid = new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE,
                "1.0", Instant.now(), cardId, 1L, accountId, "PREPAID", "ACTIVE", null,
                200_000L, 500_000L, 1_000_000L);

        service.apply(prepaid);

        assertThat(snapshot()).containsEntry("max_balance_cents", 1_000_000L);
    }

    @Test
    void a_blocked_card_keeps_its_limits_the_block_is_checked_live() {
        CardStatusChangedEvent blocked = new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE,
                "1.0", Instant.now(), cardId, 1L, accountId, "CLASSIC", "BLOCKED", "carte perdue",
                500_000L, 2_000_000L, null);

        assertThat(service.apply(blocked)).isEqualTo(Outcome.APPLIED);
        assertThat(snapshot()).containsEntry("daily_limit_cents", 500_000L);
    }

    @Test
    void a_message_without_card_is_refused_and_writes_nothing() {
        CardStatusChangedEvent noCard = new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE,
                "1.0", Instant.now(), null, 1L, accountId, "CLASSIC", "ACTIVE", null, 500_000L, 2_000_000L, null);

        assertThatThrownBy(() -> service.apply(noCard))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("cardId");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, noCard.eventId())).isZero();
    }

    @Test
    void another_event_type_is_refused() {
        CardStatusChangedEvent other = new CardStatusChangedEvent(UUID.randomUUID(), "card.operation.recorded",
                "1.0", Instant.now(), cardId, 1L, accountId, "CLASSIC", "ACTIVE", null, 500_000L, 2_000_000L, null);

        assertThatThrownBy(() -> service.apply(other)).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void a_schema_version_2_is_refused() {
        CardStatusChangedEvent v2 = new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE,
                "2.0", Instant.now(), cardId, 1L, accountId, "CLASSIC", "ACTIVE", null, 500_000L, 2_000_000L, null);

        assertThatThrownBy(() -> service.apply(v2)).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void a_negative_limit_is_refused() {
        assertThatThrownBy(() -> service.apply(event(1, -1L, 2_000_000L)))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("dailyLimitMinor");
    }

    @Test
    void a_missing_sequence_is_refused() {
        CardStatusChangedEvent noSequence = new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE,
                "1.0", Instant.now(), cardId, null, accountId, "CLASSIC", "ACTIVE", null, 500_000L, 2_000_000L, null);

        assertThatThrownBy(() -> service.apply(noSequence)).isInstanceOf(InvalidEventException.class);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private CardStatusChangedEvent event(long sequence, long daily, long monthly) {
        return new CardStatusChangedEvent(UUID.randomUUID(), CardStatusChangedEvent.TYPE, "1.0", Instant.now(),
                cardId, sequence, accountId, "CLASSIC", "ACTIVE", null, daily, monthly, null);
    }

    private Map<String, Object> snapshot() {
        return jdbc.queryForMap("""
                SELECT account_id, daily_limit_cents, monthly_limit_cents, max_balance_cents, sequence
                FROM card_snapshots WHERE card_id = ?
                """, cardId);
    }
}
