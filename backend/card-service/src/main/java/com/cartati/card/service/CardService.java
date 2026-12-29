package com.cartati.card.service;

import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.config.CardProperties;
import com.cartati.card.config.LimitsProperties;
import com.cartati.card.config.PrepaidCardProperties;
import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.CardStatusHistory;
import com.cartati.card.domain.PrepaidCard;
import com.cartati.card.domain.ProductType;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.IssueCardRequest;
import com.cartati.card.dto.IssuedCardResponse;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.InvalidIssueRequestException;
import com.cartati.card.exception.InvalidLimitsException;
import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.repository.CardHolderRepository;
import com.cartati.card.repository.CardLimitsRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardStatusHistoryRepository;
import com.cartati.card.repository.PrepaidCardRepository;

@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);
    static final String SYSTEM_ACTOR = "SYSTEM";   // issuance: the first history row (null -> ACTIVE)

    private final CardRepository cards;
    private final CardHolderRepository holders;
    private final CardStatusHistoryRepository history;
    private final CardLimitsRepository limits;
    private final PanAllocator panAllocator;
    private final CardCrypto crypto;
    private final CardProperties properties;
    private final LimitsProperties limitsProperties;
    private final PrepaidCardRepository prepaidCards;
    private final PrepaidCardProperties prepaidProperties;
    private final CardEventPublisher events;
    private final AccessPolicy access;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public CardService(CardRepository cards, CardHolderRepository holders, CardStatusHistoryRepository history,
                       CardLimitsRepository limits, PanAllocator panAllocator,
                       CardCrypto crypto, CardProperties properties, LimitsProperties limitsProperties,
                       PrepaidCardRepository prepaidCards, PrepaidCardProperties prepaidProperties,
                       CardEventPublisher events, AccessPolicy access, Clock clock) {
        this.cards = cards;
        this.holders = holders;
        this.history = history;
        this.limits = limits;
        this.panAllocator = panAllocator;
        this.crypto = crypto;
        this.properties = properties;
        this.limitsProperties = limitsProperties;
        this.prepaidCards = prepaidCards;
        this.prepaidProperties = prepaidProperties;
        this.events = events;
        this.access = access;
        this.clock = clock;
    }

    /**
     * Issues a CLASSIC or PREPAID card (CFL-120): Luhn-valid number on the product's BIN, CVV derived from the
     * number and expiry (CFL-167: never stored, the holder can see it again), expiry in
     * N years, the starting limits asked (within the bounds) or the default ones. A PREPAID card also gets its
     * row in prepaid_cards: identification level and the maximum balance it gives.
     * The card, its first history row, its limits, its prepaid row and its card.status.changed event (outbox,
     * with maxBalanceMinor for a PREPAID card) are saved in ONE transaction. The returned number and CVV are
     * the only clear copies: never stored or logged.
     */
    @Transactional
    public IssuedCardResponse issue(IssueCardRequest request) {
        ProductType product = request.productTypeOrDefault();
        checkProductRules(request, product);
        long daily = request.dailyLimitMinor() == null ? limitsProperties.defaultDailyMinor() : request.dailyLimitMinor();
        long monthly = request.monthlyLimitMinor() == null
                ? limitsProperties.defaultMonthlyMinor() : request.monthlyLimitMinor();
        checkLimits(daily, monthly);
        UUID holderId = request.holderId();
        UUID accountId = request.accountId();
        if (!holders.existsById(holderId)) {
            throw new CardHolderNotFoundException(holderId);
        }
        String bin = product == ProductType.PREPAID ? prepaidProperties.bin() : properties.bin();
        String pan = panAllocator.newUniquePan(bin);
        YearMonth expiry = YearMonth.now(clock.withZone(ZoneOffset.UTC)).plusYears(properties.validityYears());
        String cvv = crypto.derivedCvv(pan, expiry.getMonthValue(), expiry.getYear());

        Card card = cards.saveAndFlush(new Card(holderId, product, crypto.encryptPan(pan),
                CardNumberGenerator.mask(pan), crypto.panHash(pan), crypto.cvvHmac(pan, cvv),
                expiry.getMonthValue(), expiry.getYear(), accountId, clock.instant()));
        history.save(new CardStatusHistory(card.getId(), null, CardStatus.ACTIVE, SYSTEM_ACTOR, clock.instant()));
        CardLimits cardLimits = limits.save(new CardLimits(card.getId(), daily, monthly, clock.instant()));
        if (product == ProductType.PREPAID) {
            prepaidCards.saveAndFlush(new PrepaidCard(card.getId(), request.kycLevel(),
                    prepaidProperties.maxBalanceMinor(request.kycLevel()), clock.instant()));
        }
        events.cardStatusChanged(card, cardLimits, null);

        log.info("Carte émise id={} type={} pan={} porteur={}", card.getId(), product, card.getPanMasked(), holderId);
        return new IssuedCardResponse(CardResponse.from(card), pan, cvv);
    }

    private static void checkProductRules(IssueCardRequest request, ProductType product) {
        if (product == ProductType.VIRTUAL) {
            throw InvalidIssueRequestException.virtualNotHere();
        }
        if (product == ProductType.PREPAID && request.kycLevel() == null) {
            throw InvalidIssueRequestException.kycLevelRequired();
        }
        if (product != ProductType.PREPAID && request.kycLevel() != null) {
            throw InvalidIssueRequestException.kycLevelOnlyForPrepaid();
        }
    }

    /** Same bounds as a later change of limits (CFL-155): 400 outside them, 400 if daily is above monthly. */
    private void checkLimits(long daily, long monthly) {
        if (daily < limitsProperties.minDailyMinor() || daily > limitsProperties.maxDailyMinor()) {
            throw InvalidLimitsException.outOfBounds("journalier",
                    limitsProperties.minDailyMinor(), limitsProperties.maxDailyMinor());
        }
        if (monthly < limitsProperties.minMonthlyMinor() || monthly > limitsProperties.maxMonthlyMinor()) {
            throw InvalidLimitsException.outOfBounds("mensuel",
                    limitsProperties.minMonthlyMinor(), limitsProperties.maxMonthlyMinor());
        }
        if (daily > monthly) {
            throw InvalidLimitsException.dailyAboveMonthly();
        }
    }

    /** One card, masked. 404 if unknown, 403 if it is not the caller's (unless AGENT or ADMIN). */
    @Transactional(readOnly = true)
    public Card get(UUID id, CallerIdentity caller) {
        Card card = cards.findById(id).orElseThrow(() -> new CardNotFoundException(id));
        access.checkCard(card, caller);
        return card;
    }

    /** The holder's cards, newest first. 404 if unknown, 403 if not the caller's (unless AGENT or ADMIN). */
    @Transactional(readOnly = true)
    public List<Card> listForHolder(UUID holderId, CallerIdentity caller) {
        CardHolder holder = holders.findById(holderId).orElseThrow(() -> new CardHolderNotFoundException(holderId));
        access.checkHolder(holder, caller);
        return cards.findByHolderIdOrderByCreatedAtDesc(holderId);
    }
}
