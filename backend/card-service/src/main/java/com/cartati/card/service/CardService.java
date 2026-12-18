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
import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.CardStatusHistory;
import com.cartati.card.domain.ProductType;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.IssuedCardResponse;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.repository.CardHolderRepository;
import com.cartati.card.repository.CardLimitsRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardStatusHistoryRepository;

@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);
    private static final int MAX_NUMBER_ATTEMPTS = 5;
    static final String SYSTEM_ACTOR = "SYSTEM";   // issuance: the first history row (null -> ACTIVE)

    private final CardRepository cards;
    private final CardHolderRepository holders;
    private final CardStatusHistoryRepository history;
    private final CardLimitsRepository limits;
    private final CardNumberGenerator generator;
    private final CardCrypto crypto;
    private final CardProperties properties;
    private final LimitsProperties limitsProperties;
    private final CardEventPublisher events;
    private final AccessPolicy access;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public CardService(CardRepository cards, CardHolderRepository holders, CardStatusHistoryRepository history,
                       CardLimitsRepository limits, CardNumberGenerator generator, CardCrypto crypto,
                       CardProperties properties, LimitsProperties limitsProperties, CardEventPublisher events,
                       AccessPolicy access, Clock clock) {
        this.cards = cards;
        this.holders = holders;
        this.history = history;
        this.limits = limits;
        this.generator = generator;
        this.crypto = crypto;
        this.properties = properties;
        this.limitsProperties = limitsProperties;
        this.events = events;
        this.access = access;
        this.clock = clock;
    }

    /**
     * Issues a CLASSIC card: Luhn-valid number on our BIN, random CVV, expiry in N years, default limits.
     * The card, its first history row, its limits and its card.status.changed event (outbox) are saved in
     * ONE transaction. The returned number and CVV are the only clear copies: never stored or logged.
     */
    @Transactional
    public IssuedCardResponse issue(UUID holderId, UUID accountId) {
        if (!holders.existsById(holderId)) {
            throw new CardHolderNotFoundException(holderId);
        }
        String pan = newUniquePan();
        String cvv = generator.generateCvv();
        YearMonth expiry = YearMonth.now(clock.withZone(ZoneOffset.UTC)).plusYears(properties.validityYears());

        Card card = cards.saveAndFlush(new Card(holderId, ProductType.CLASSIC, crypto.encryptPan(pan),
                CardNumberGenerator.mask(pan), crypto.panHash(pan), crypto.cvvHmac(pan, cvv),
                expiry.getMonthValue(), expiry.getYear(), accountId, clock.instant()));
        history.save(new CardStatusHistory(card.getId(), null, CardStatus.ACTIVE, SYSTEM_ACTOR, clock.instant()));
        CardLimits cardLimits = limits.save(new CardLimits(card.getId(), limitsProperties.defaultDailyMinor(),
                limitsProperties.defaultMonthlyMinor(), clock.instant()));
        events.cardStatusChanged(card, cardLimits, null);

        log.info("Carte émise id={} pan={} porteur={}", card.getId(), card.getPanMasked(), holderId);
        return new IssuedCardResponse(CardResponse.from(card), pan, cvv);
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

    /** A random number can collide with an existing card: try again (pan_hash is UNIQUE anyway). */
    private String newUniquePan() {
        for (int attempt = 0; attempt < MAX_NUMBER_ATTEMPTS; attempt++) {
            String pan = generator.generatePan(properties.bin());
            if (!cards.existsByPanHash(crypto.panHash(pan))) {
                return pan;
            }
        }
        throw new IllegalStateException("could not generate a free card number");
    }
}
