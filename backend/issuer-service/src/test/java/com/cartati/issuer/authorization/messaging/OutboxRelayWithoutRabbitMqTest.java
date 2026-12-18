package com.cartati.issuer.authorization.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.support.FakeCardService;
import com.cartati.issuer.authorization.support.LogCapture;
import com.cartati.issuer.authorization.support.TestBeans;

/**
 * CFL-158: RabbitMQ is down (nothing listens on its port). Payments do not depend on it: they only write
 * to outbox_events, and the relay keeps the event until RabbitMQ is back. Nothing is lost, nothing waits.
 */
@Testcontainers
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.outbox.enabled=true",
        "cartati.outbox.poll-ms=100",
        "spring.rabbitmq.host=localhost",
        "spring.rabbitmq.port=1",                  // nothing there
        "spring.rabbitmq.connection-timeout=500ms"
})
@Import(TestBeans.class)
// The relay runs on its own thread: close this context at the end of the class, while its database and
// RabbitMQ still exist, instead of keeping it running against stopped containers until the JVM exits.
@DirtiesContext
class OutboxRelayWithoutRabbitMqTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired AuthorizationService authorizations;
    @Autowired FakeCardService cardService;
    @Autowired JdbcTemplate jdbc;

    private LogCapture logs;

    @BeforeEach
    void aCardWithMoney() {
        UUID accountId = jdbc.queryForObject("""
                INSERT INTO accounts (account_type, balance_cents, owner_user_id, agent_id)
                VALUES ('CHECKING', 100000, gen_random_uuid(), gen_random_uuid()) RETURNING id
                """, UUID.class);
        UUID cardId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents, sequence)
                VALUES (?, ?, 50000, 200000, 0)
                """, cardId, accountId);
        cardService.behaviour = call -> new CardVerificationResponse(UUID.randomUUID(), CardCheckResult.OK,
                cardId, accountId, "CLASSIC", "ACTIVE", "497010******1234", Instant.now());
        logs = LogCapture.start();
    }

    @AfterEach
    void stopCapture() {
        logs.close();
    }

    @Test
    void payments_are_approved_at_once_and_their_events_wait_in_the_table() throws Exception {
        authorizations.authorize(payment(1_000L));   // warm-up: the first call of a context is slower

        AuthorizationRequest request = payment(20_000L);
        long start = System.nanoTime();
        AuthorizationStatus status = authorizations.authorize(request).status();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(status).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(took).isLessThan(Duration.ofSeconds(2));   // the switch's budget

        Thread.sleep(1_500);   // several passes of the relay, all failing
        assertThat(logs.text()).contains("nouvel essai plus tard");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM outbox_events
                WHERE payload->>'transactionId' = ? AND published_at IS NULL
                """, Integer.class, request.transactionId().toString())).isEqualTo(1);
    }

    private static AuthorizationRequest payment(long amountMinor) {
        return new AuthorizationRequest(UUID.randomUUID(), amountMinor, "MAD", "4970101234561234", "12/27",
                "123", null, AuthorizationRequest.Channel.TERMINAL, "M-001", "MA", Instant.now());
    }
}
