package com.cartati.card.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import com.cartati.card.exception.InvalidEventException;
import com.cartati.card.service.CardOperationService;

/**
 * Consumes card.operation.recorded (queue card-service.card.operation.recorded) and fills the card history.
 *
 * <ul>
 *   <li>The message is acknowledged only when this method returns, so after CardOperationService committed.</li>
 *   <li>A technical error (database down…) is retried 3 times (application.yml), then the message goes to the
 *       dead-letter queue. An invalid event goes there too: it would never succeed.</li>
 *   <li>cartati.consumers.enabled=false keeps it stopped (tests that run without RabbitMQ).</li>
 *   <li>Logs carry ids only: the event has no PAN, CVV or OTP, and none is ever logged.</li>
 * </ul>
 */
@Component
public class CardOperationListener {

    private static final Logger log = LoggerFactory.getLogger(CardOperationListener.class);

    private final CardOperationService operations;

    public CardOperationListener(CardOperationService operations) {
        this.operations = operations;
    }

    @RabbitListener(queues = CardOperationRecordedEvent.QUEUE, autoStartup = "${cartati.consumers.enabled:true}")
    public void onOperationRecorded(CardOperationRecordedEvent event) {
        try {
            operations.record(event);
        } catch (InvalidEventException e) {
            log.warn("Événement {} rejeté (eventId={}) : {}", CardOperationRecordedEvent.TYPE, event.eventId(),
                    e.getMessage());
            throw new AmqpRejectAndDontRequeueException(e.getMessage(), e);
        }
    }
}
