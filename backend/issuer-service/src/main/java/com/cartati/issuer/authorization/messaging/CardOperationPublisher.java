package com.cartati.issuer.authorization.messaging;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.OutboxEvent;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Builds card.operation.recorded and writes it to outbox_events (CFL-158). It does NOT talk to RabbitMQ:
 * OutboxRelay does, later. MANDATORY: it must run inside the transaction of the decision, so the decision
 * and its event are saved together or not at all. Called outside a transaction, it fails at once instead of
 * losing the guarantee.
 */
@Component
public class CardOperationPublisher {

    private static final Logger log = LoggerFactory.getLogger(CardOperationPublisher.class);

    private final OutboxEventRepository outbox;
    private final ObjectMapper json;
    private final Clock clock;

    public CardOperationPublisher(OutboxEventRepository outbox, ObjectMapper json, Clock clock) {
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
    }

    /**
     * One event per FINAL decision of a payment (AUTORISEE or REFUSEE) on a card card-service knows.
     * Nothing for:
     * <ul>
     *   <li>OTP_REQUIRED: the payment is not decided yet;</li>
     *   <li>a refusal without card (CARTE_INCONNUE, card-service down): card-service could not tell
     *       which card it belongs to.</li>
     * </ul>
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void authorizationDecided(Authorization authorization) {
        AuthorizationStatus status = authorization.getStatus();
        if (status != AuthorizationStatus.AUTORISEE && status != AuthorizationStatus.REFUSEE) {
            return;
        }
        if (authorization.getCardId() == null) {
            return;
        }
        Instant now = clock.instant();
        RefusalCode refusalCode = status == AuthorizationStatus.REFUSEE ? authorization.getRefusalCode() : null;
        CardOperationRecordedEvent event = new CardOperationRecordedEvent(
                UUID.randomUUID(), CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.SCHEMA_VERSION,
                authorization.getUpdatedAt(),
                authorization.getTransactionId(),      // operationId = transactionId for an AUTHORIZATION
                authorization.getTransactionId(),
                CardOperationRecordedEvent.AUTHORIZATION,
                authorization.getCardId(), status, refusalCode,
                authorization.getAmountCents(), authorization.getCurrency(), authorization.getMerchantId(),
                null);                                  // balanceAfterMinor: to agree on with P6
        outbox.save(new OutboxEvent(event.eventId(), event.eventType(), toJson(event), now));
        log.info("Événement {} ajouté à l'outbox : status={} eventId={}", event.eventType(), status,
                event.eventId());
    }

    private String toJson(CardOperationRecordedEvent event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + event.eventType(), e);
        }
    }
}
