package com.cartati.card.messaging;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.OutboxEvent;
import com.cartati.card.domain.PrepaidCard;
import com.cartati.card.domain.ProductType;
import com.cartati.card.repository.OutboxEventRepository;
import com.cartati.card.repository.PrepaidCardRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Builds card.status.changed and writes it to outbox_events. It does NOT talk to RabbitMQ: OutboxRelay does.
 * MANDATORY: it must run inside the transaction of the change, so the change and its event are saved
 * together or not at all. Called outside a transaction, it fails at once instead of losing the guarantee.
 */
@Component
public class CardEventPublisher {

    /** The exchange of card events (topic, durable). */
    public static final String CARDS_EXCHANGE = "cards";

    private final OutboxEventRepository outbox;
    private final PrepaidCardRepository prepaidCards;
    private final ObjectMapper json;
    private final Clock clock;

    public CardEventPublisher(OutboxEventRepository outbox, PrepaidCardRepository prepaidCards, ObjectMapper json,
                              Clock clock) {
        this.outbox = outbox;
        this.prepaidCards = prepaidCards;
        this.json = json;
        this.clock = clock;
    }

    /**
     * @param card   the card AFTER the change, flushed, so that its version is the new one
     * @param limits its current limits
     * @param reason optional reason of a status change
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cardStatusChanged(Card card, CardLimits limits, String reason) {
        Instant now = clock.instant();
        CardStatusChangedEvent event = new CardStatusChangedEvent(
                UUID.randomUUID(), CardStatusChangedEvent.TYPE, CardStatusChangedEvent.SCHEMA_VERSION, now,
                card.getId(), card.getVersion(), card.getAccountId(), card.getProductType(), card.getStatus(),
                reason, limits.getDailyLimitMinor(), limits.getMonthlyLimitMinor(), maxBalanceMinor(card));
        outbox.save(new OutboxEvent(event.eventId(), event.eventType(), toJson(event), now));
    }

    /**
     * PREPAID card (CFL-120): its maximum balance, in EVERY event (the event is always the card's full state),
     * so issuer-service can refuse a top-up above it. Null, so absent from the message, for the other cards.
     */
    private Long maxBalanceMinor(Card card) {
        if (card.getProductType() != ProductType.PREPAID) {
            return null;
        }
        return prepaidCards.findById(card.getId()).map(PrepaidCard::getMaxBalanceMinor)
                .orElseThrow(() -> new IllegalStateException("prepaid card without prepaid_cards row " + card.getId()));
    }

    private String toJson(CardStatusChangedEvent event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + event.eventType(), e);
        }
    }
}
