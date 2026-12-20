package com.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.client.CardServiceClient;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardVerificationRequest;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;

/**
 * Starts the service with every background part ON, as in Docker. The other tests turn them off
 * (src/test/resources/config/application.yml), so a wrong setting of one of them was seen by no test: the
 * service did not start in Docker ("60s" refused by @Scheduled) while the build was green.
 * Add here any new "enabled: false" of the test settings.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "management.tracing.enabled=false",
        "cartati.consumers.enabled=true",
        "cartati.outbox.enabled=true",
        "cartati.otp-cleanup.enabled=true",
        "cartati.issuer.hold-release.enabled=true"
})
@Testcontainers
// background threads run in this context: close it while its database and RabbitMQ still exist
@DirtiesContext
class StartsLikeInDockerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @Autowired ScheduledTaskHolder scheduled;
    @Autowired CardServiceClient cardService;

    @Test
    void the_expired_codes_are_wiped_every_minute_and_the_outbox_is_sent_every_half_second() {
        assertThat(delayOf("OtpCodeCleanup")).isEqualTo(Duration.ofSeconds(60));
        assertThat(delayOf("HoldReleaseJob")).isEqualTo(Duration.ofSeconds(60));   // CFL-159
        assertThat(delayOf("OutboxRelay")).isEqualTo(Duration.ofMillis(500));
    }

    @Test
    void a_card_service_not_registered_yet_is_unavailable_not_an_unexpected_error() {
        // the real load balancer, which knows no card-service: the first minute after a start
        CardVerificationRequest request = CardVerificationRequest.from(new AuthorizationRequest(UUID.randomUUID(),
                20_000L, "MAD", "4970101234561234", "12/27", "987", null, AuthorizationRequest.Channel.TERMINAL,
                "M-001", "MA", Instant.now()));

        assertThatThrownBy(() -> cardService.verify(request)).isInstanceOf(CardServiceUnavailableException.class);
    }

    private Duration delayOf(String className) {
        return scheduled.getScheduledTasks().stream()
                .filter(task -> task.toString().contains(className))
                .map(task -> ((FixedDelayTask) task.getTask()).getIntervalDuration())
                .findFirst()
                .orElseThrow(() -> new AssertionError(className + " is not scheduled"));
    }
}
