package com.cartati.card.service;

import java.time.Clock;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.CardStatusHistory;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.CardStatusChangeForbiddenException;
import com.cartati.card.exception.InvalidLimitsException;
import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.repository.CardLimitsRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardStatusHistoryRepository;

/**
 * What a holder controls on a card (CFL-72): block, unblock, opposition, daily and monthly limits.
 *
 * <p>Every change runs in one transaction that: locks the card row, applies the change, writes the
 * history (for a status), and writes card.status.changed to the outbox with the new version as sequence.
 *
 * <p>Effect on payments: immediate for the status, because issuer-service asks card-service live for every
 * payment (CFL-73). The limits reach issuer-service through the event.
 *
 * <p>Who may do it: not checked yet. The check that the card belongs to the caller (X-User-Id from the
 * gateway's JWT) is a separate ticket. Until then the actor is SYSTEM.
 */
@Service
public class CardControlService {

    private static final Logger log = LoggerFactory.getLogger(CardControlService.class);

    private final CardRepository cards;
    private final CardLimitsRepository limits;
    private final CardStatusHistoryRepository history;
    private final LimitsProperties limitsProperties;
    private final CardEventPublisher events;
    private final Clock clock;

    public CardControlService(CardRepository cards, CardLimitsRepository limits, CardStatusHistoryRepository history,
                              LimitsProperties limitsProperties, CardEventPublisher events, Clock clock) {
        this.cards = cards;
        this.limits = limits;
        this.history = history;
        this.limitsProperties = limitsProperties;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Moves the card to {@code target} (ACTIVE to unblock, BLOCKED, OPPOSED).
     * Same status again: nothing changes and no event is sent (a double click is harmless).
     * A forbidden move (e.g. anything after OPPOSED): 409 CARD_STATUS_CHANGE_FORBIDDEN.
     */
    @Transactional
    public Card changeStatus(UUID cardId, CardStatus target, String reason) {
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        CardStatus from = card.getStatus();
        if (from == target) {
            return card;
        }
        if (!from.canMoveTo(target)) {
            throw new CardStatusChangeForbiddenException(from, target);
        }
        card.moveTo(target);
        cards.flush();   // the new version is now on the card: it becomes the event's sequence
        history.save(new CardStatusHistory(card.getId(), from, target, CardService.SYSTEM_ACTOR, clock.instant()));
        events.cardStatusChanged(card, currentLimits(cardId), reason);
        log.info("Statut de carte changé id={} pan={} {} -> {}", card.getId(), card.getPanMasked(), from, target);
        return card;
    }

    /** The card's limits; the default ones for a card issued before limits existed. */
    @Transactional(readOnly = true)
    public CardLimits getLimits(UUID cardId) {
        if (!cards.existsById(cardId)) {
            throw new CardNotFoundException(cardId);
        }
        return currentLimits(cardId);
    }

    /** New limits in cents: daily ≤ monthly, each ≤ the configured ceiling. Sends card.status.changed. */
    @Transactional
    public CardLimits changeLimits(UUID cardId, long dailyMinor, long monthlyMinor) {
        if (dailyMinor > limitsProperties.maxDailyMinor()) {
            throw InvalidLimitsException.tooHigh("journalier", limitsProperties.maxDailyMinor());
        }
        if (monthlyMinor > limitsProperties.maxMonthlyMinor()) {
            throw InvalidLimitsException.tooHigh("mensuel", limitsProperties.maxMonthlyMinor());
        }
        if (dailyMinor > monthlyMinor) {
            throw InvalidLimitsException.dailyAboveMonthly();
        }
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        CardLimits cardLimits = currentLimits(cardId);
        cardLimits.change(dailyMinor, monthlyMinor);
        limits.save(cardLimits);
        cards.flush();
        events.cardStatusChanged(card, cardLimits, null);
        log.info("Plafonds de carte changés id={} journalier={} mensuel={}", card.getId(), dailyMinor, monthlyMinor);
        return cardLimits;
    }

    private CardLimits currentLimits(UUID cardId) {
        return limits.findById(cardId).orElseGet(() -> new CardLimits(cardId,
                limitsProperties.defaultDailyMinor(), limitsProperties.defaultMonthlyMinor(), clock.instant()));
    }
}
