package com.cartati.issuer.authorization.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import com.cartati.issuer.authorization.service.CardSnapshotService;

/**
 * Listens to card.status.changed (CFL-157) and keeps the limits of the card in card_snapshots.
 *
 * <ul>
 *   <li>Applied, duplicate or older: the message is acknowledged, its job is done.</li>
 *   <li>Invalid message: InvalidEventException, the dead-letter queue at once (no retry).</li>
 *   <li>Other failure (database down...): 3 attempts, then the dead-letter queue.</li>
 * </ul>
 * Off when cartati.consumers.enabled=false (most tests have no RabbitMQ).
 */
@Component
public class CardStatusChangedListener {

    private static final Logger log = LoggerFactory.getLogger(CardStatusChangedListener.class);

    private final CardSnapshotService snapshots;

    public CardStatusChangedListener(CardSnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    @RabbitListener(queues = CardStatusChangedEvent.QUEUE, autoStartup = "${cartati.consumers.enabled:true}")
    public void onCardStatusChanged(CardStatusChangedEvent event) {
        CardSnapshotService.Outcome outcome = snapshots.apply(event);
        log.info("card.status.changed eventId={} cardId={} sequence={} : {}",
                event.eventId(), event.cardId(), event.sequence(), outcome);
    }
}
