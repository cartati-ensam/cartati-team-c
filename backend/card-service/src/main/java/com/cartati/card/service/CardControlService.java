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
 * <p>Who may do it (CFL-155): the card's holder, or an AGENT or ADMIN (see {@link AccessPolicy}). The history
 * records the caller's user id as the actor.
 */
@Service
public class CardControlService {

    private static final Logger log = LoggerFactory.getLogger(CardControlService.class);

    private final CardRepository cards;
    private final CardLimitsRepository limits;
    private final CardStatusHistoryRepository history;
    private final LimitsProperties limitsProperties;
    private final CardEventPublisher events;
    private final AccessPolicy access;
    private final WalletService wallet;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public CardControlService(CardRepository cards, CardLimitsRepository limits, CardStatusHistoryRepository history,
                              LimitsProperties limitsProperties, CardEventPublisher events, AccessPolicy access,
                              WalletService wallet, Clock clock) {
        this.cards = cards;
        this.limits = limits;
        this.history = history;
        this.limitsProperties = limitsProperties;
        this.events = events;
        this.access = access;
        this.wallet = wallet;
        this.clock = clock;
    }

    /**
     * Moves the card to {@code target} (ACTIVE to unblock, BLOCKED, OPPOSED).
     * Same status again: nothing changes and no event is sent (a double click is harmless).
     * A forbidden move (e.g. anything after OPPOSED): 409 CARD_STATUS_CHANGE_FORBIDDEN.
     * Not the caller's card: 403, nothing changes (the version increment of the lock is rolled back).
     */
    @Transactional
    public Card changeStatus(UUID cardId, CardStatus target, String reason, CallerIdentity caller) {
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        access.checkCard(card, caller);
        CardStatus from = card.getStatus();
        if (from == target) {
            return card;
        }
        if (!from.canMoveTo(target)) {
            throw new CardStatusChangeForbiddenException(from, target);
        }
        card.moveTo(target);
        cards.flush();   // the new version is now on the card: it becomes the event's sequence
        history.save(new CardStatusHistory(card.getId(), from, target, caller.userId().toString(), clock.instant()));
        events.cardStatusChanged(card, currentLimits(cardId), reason);
        if (target == CardStatus.OPPOSED) {
            wallet.revokeOnOpposition(cardId);   // final: its wallet token is revoked too (CFL-133)
        }
        log.info("Statut de carte changé id={} pan={} {} -> {}", card.getId(), card.getPanMasked(), from, target);
        return card;
    }

    /** The card's limits; the default ones for a card issued before limits existed. */
    @Transactional(readOnly = true)
    public CardLimits getLimits(UUID cardId, CallerIdentity caller) {
        Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        access.checkCard(card, caller);
        return currentLimits(cardId);
    }

    /**
     * New limits in cents: each within its configured bounds (min and max included), daily ≤ monthly.
     * Sends card.status.changed. The access check comes first, so a stranger learns nothing from a 400.
     */
    @Transactional
    public CardLimits changeLimits(UUID cardId, long dailyMinor, long monthlyMinor, CallerIdentity caller) {
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        access.checkCard(card, caller);
        if (dailyMinor < limitsProperties.minDailyMinor() || dailyMinor > limitsProperties.maxDailyMinor()) {
            throw InvalidLimitsException.outOfBounds("journalier",
                    limitsProperties.minDailyMinor(), limitsProperties.maxDailyMinor());
        }
        if (monthlyMinor < limitsProperties.minMonthlyMinor() || monthlyMinor > limitsProperties.maxMonthlyMinor()) {
            throw InvalidLimitsException.outOfBounds("mensuel",
                    limitsProperties.minMonthlyMinor(), limitsProperties.maxMonthlyMinor());
        }
        if (dailyMinor > monthlyMinor) {
            throw InvalidLimitsException.dailyAboveMonthly();
        }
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
