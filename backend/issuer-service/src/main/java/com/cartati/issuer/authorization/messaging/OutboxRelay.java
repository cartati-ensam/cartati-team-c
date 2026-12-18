package com.cartati.issuer.authorization.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.issuer.authorization.domain.OutboxEvent;
import com.cartati.issuer.authorization.repository.OutboxEventRepository;

/**
 * Sends the events of outbox_events to RabbitMQ, oldest first, then marks them published (CFL-158).
 *
 * <ul>
 *   <li>An event is marked published only after RabbitMQ CONFIRMED it (publisher confirms).</li>
 *   <li>RabbitMQ down: the event stays in the table and leaves at the next run. Nothing is lost, and the
 *       payments never wait for RabbitMQ: they only write to the table.</li>
 *   <li>On the first failure the run stops, so the events always leave in order.</li>
 *   <li>At-least-once: after a crash between "confirmed" and "marked", an event can be sent twice. The
 *       consumer ignores the duplicate with its processed_events table (same eventId).</li>
 * </ul>
 * The transaction is opened with a TransactionTemplate, not @Transactional: a @Transactional on a
 * method called by @Scheduled from the same class could be silently ignored.
 */
@Component
@ConditionalOnProperty(name = "cartati.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long CONFIRM_TIMEOUT_MS = 5_000;

    /** routing key → exchange. One line per event this module produces. */
    private static final Map<String, String> EXCHANGES = Map.of(
            CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.EXCHANGE);

    private final OutboxEventRepository outbox;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final int batchSize;

    public OutboxRelay(OutboxEventRepository outbox, RabbitTemplate rabbit, TransactionTemplate transaction,
                       Clock clock, @Value("${cartati.outbox.batch-size:50}") int batchSize) {
        this.outbox = outbox;
        this.rabbit = rabbit;
        this.transaction = transaction;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${cartati.outbox.poll-ms:500}")
    public void publishPending() {
        transaction.executeWithoutResult(status -> {
            List<OutboxEvent> pending = outbox.lockNextToPublish(batchSize);
            for (OutboxEvent event : pending) {
                try {
                    send(event);
                    event.markPublished(clock.instant());
                } catch (RuntimeException e) {
                    // stop here: the next run retries this event and the ones after it, in order
                    log.warn("Publication de l'événement {} ({}) impossible, nouvel essai plus tard : {}",
                            event.getId(), event.getEventType(), e.getMessage());
                    break;
                }
            }
        });
    }

    private void send(OutboxEvent event) {
        String exchange = EXCHANGES.get(event.getEventType());
        if (exchange == null) {
            throw new IllegalStateException("no exchange for " + event.getEventType());
        }
        Message message = MessageBuilder.withBody(event.getPayload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setMessageId(event.getId().toString())
                .setType(event.getEventType())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        rabbit.invoke(operations -> {
            operations.send(exchange, event.getEventType(), message);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
        log.info("Événement publié {} eventId={}", event.getEventType(), event.getId());
    }
}
