package com.cartati.card.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.CardStatusHistory;
import com.cartati.card.domain.ProductType;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.PrepaidClosureRefusedException;
import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.repository.CardLimitsRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardStatusHistoryRepository;
import com.cartati.card.repository.PrepaidCardRepository;
import com.cartati.card.repository.VirtualCardRepository;

/**
 * Closing a prepaid card and paying out what is left on it (CFL-123, contract
 * issuer-service.provides-to.card-service). The money is in issuer_db, the card in card_db: two steps, in this order.
 * <ol>
 *   <li>issuer-service closes the PREPAID account and pays out its balance (to a current account, or in cash at the
 *       counter), in one transaction of its own. No transaction is open here during that call: nothing is locked
 *       while waiting for the network. Refused (a payment not captured yet: 409 HOLD_PENDING) or no answer within
 *       2 s (503): the card stays as it is and the agent retries.</li>
 *   <li>Only after its 200, ONE local transaction: the card row is locked, the card becomes CLOSED, its history
 *       and card.status.changed (CLOSED) are written, the virtual cards made from it are closed too, and its
 *       wallet token is revoked.</li>
 * </ol>
 * If step 2 fails after step 1, the account is already closed (every payment is refused at the issuer) and the
 * agent's retry is harmless: the issuer answers the same payout again, and step 2 runs again.
 * The transaction of step 2 is a {@link TransactionTemplate}, not a {@code @Transactional} method called from this
 * same class (which would have no effect: the call would not go through the Spring proxy).
 *
 * <p>Who may do it: an AGENT or ADMIN, at the counter (cash payout).
 */
@Service
public class PrepaidClosureService {

    static final String CLOSURE_REASON = "clôture de la carte prépayée, solde remboursé";

    private static final Logger log = LoggerFactory.getLogger(PrepaidClosureService.class);

    private final CardRepository cards;
    private final PrepaidCardRepository prepaidCards;
    private final VirtualCardRepository virtualCards;
    private final CardStatusHistoryRepository history;
    private final CardLimitsRepository limits;
    private final LimitsProperties limitsProperties;
    private final CardEventPublisher events;
    private final AccessPolicy access;
    private final WalletService wallet;
    private final IssuerAccounts issuer;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public PrepaidClosureService(CardRepository cards, PrepaidCardRepository prepaidCards,
                                 VirtualCardRepository virtualCards, CardStatusHistoryRepository history,
                                 CardLimitsRepository limits, LimitsProperties limitsProperties,
                                 CardEventPublisher events, AccessPolicy access, WalletService wallet,
                                 IssuerAccounts issuer, TransactionTemplate transaction, Clock clock) {
        this.cards = cards;
        this.prepaidCards = prepaidCards;
        this.virtualCards = virtualCards;
        this.history = history;
        this.limits = limits;
        this.limitsProperties = limitsProperties;
        this.events = events;
        this.access = access;
        this.wallet = wallet;
        this.issuer = issuer;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** The card after the closing, and what the issuer paid out. */
    public record Closure(Card card, IssuerAccounts.Payout payout) {
    }

    /**
     * Closes the prepaid card {@code cardId}. Idempotent: a card already closed gives the same payout again.
     *
     * @param targetAccountId current account that receives the balance; null = cash at the counter
     */
    public Closure close(UUID cardId, UUID targetAccountId, CallerIdentity caller) {
        access.requireStaff(caller);
        Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        if (card.getProductType() != ProductType.PREPAID) {
            throw PrepaidClosureRefusedException.notPrepaid();
        }
        if (card.getAccountId().equals(targetAccountId)) {
            throw PrepaidClosureRefusedException.targetIsTheSameAccount();
        }

        // step 1, outside any transaction: the issuer pays out the balance and closes the account
        IssuerAccounts.Payout payout = issuer.closeAccount(card.getAccountId(), cardId, targetAccountId);

        // step 2, one local transaction
        Card closed = transaction.execute(status -> closeCard(cardId, caller.userId().toString()));
        log.info("Carte prépayée clôturée id={} pan={} remboursé={} centimes ({})",
                cardId, closed.getPanMasked(), payout.paidOutMinor(), payout.payout());
        return new Closure(closed, payout);
    }

    private Card closeCard(UUID cardId, String actor) {
        Instant now = clock.instant();
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        prepaidCards.findById(cardId).ifPresent(prepaid -> prepaid.markClosed(now));
        closeOne(card, actor, now);
        for (UUID virtualId : virtualCards.findCardIdsByParentCardId(cardId)) {
            cards.findForChangeById(virtualId).ifPresent(virtual -> closeOne(virtual, actor, now));
        }
        return card;
    }

    /** CLOSED + history + card.status.changed + wallet token revoked. Already closed or opposed: nothing to do. */
    private void closeOne(Card card, String actor, Instant now) {
        CardStatus from = card.getStatus();
        if (!card.close()) {
            return;
        }
        cards.flush();   // the new version is on the card: it becomes the event's sequence
        history.save(new CardStatusHistory(card.getId(), from, CardStatus.CLOSED, actor, now));
        events.cardStatusChanged(card, currentLimits(card.getId(), now), CLOSURE_REASON);
        wallet.revokeOnOpposition(card.getId());   // a closed card has no wallet token left either
    }

    private CardLimits currentLimits(UUID cardId, Instant now) {
        return limits.findById(cardId).orElseGet(() -> new CardLimits(cardId,
                limitsProperties.defaultDailyMinor(), limitsProperties.defaultMonthlyMinor(), now));
    }
}
