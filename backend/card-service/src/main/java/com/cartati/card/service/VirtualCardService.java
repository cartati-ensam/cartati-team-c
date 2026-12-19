package com.cartati.card.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.config.VirtualCardProperties;
import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardLimits;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.CardStatusHistory;
import com.cartati.card.domain.ProductType;
import com.cartati.card.domain.VirtualCard;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.CreateVirtualCardRequest;
import com.cartati.card.dto.VirtualCardResponse;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.VirtualCardRefusedException;
import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.repository.CardLimitsRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardStatusHistoryRepository;
import com.cartati.card.repository.VirtualCardRepository;

/**
 * Temporary virtual cards (CFL-126, cahier §4 "Carte virtuelle temporaire").
 *
 * <p>Creation, in ONE transaction: the parent card's row is locked, then the card (product VIRTUAL, own BIN,
 * same holder and account as the parent), its 3 rules, its first history row, its limits and its
 * card.status.changed event (outbox). The limits are daily = monthly = the maximum amount, so issuer-service
 * already refuses a bigger payment with PLAFOND_DEPASSE.
 *
 * <p>Idempotency: the same Idempotency-Key gives the same card back (200, without pan and cvv), never a
 * second card. The lock on the parent card makes two simultaneous requests run one after the other.
 *
 * <p>Expiry: {@link VirtualCardExpiryJob} closes every virtual card whose validity is over (CLOSED, actor
 * SYSTEM, event sent). Between valid_until and the job's next run, the card check refuses it anyway
 * (VIRTUAL_EXPIRED, CFL-128).
 */
@Service
public class VirtualCardService {

    private static final Logger log = LoggerFactory.getLogger(VirtualCardService.class);
    static final String EXPIRY_REASON = "validité de la carte virtuelle terminée";
    private static final EnumSet<CardStatus> OPEN_STATUSES = EnumSet.of(CardStatus.ACTIVE, CardStatus.BLOCKED);

    private final CardRepository cards;
    private final VirtualCardRepository virtualCards;
    private final CardLimitsRepository limits;
    private final CardStatusHistoryRepository history;
    private final PanAllocator panAllocator;
    private final CardNumberGenerator generator;
    private final CardCrypto crypto;
    private final VirtualCardProperties properties;
    private final LimitsProperties limitsProperties;
    private final CardEventPublisher events;
    private final AccessPolicy access;
    private final Clock clock;

    /** What the controller needs: the body, and whether a card was created (201) or found again (200). */
    public record Creation(VirtualCardResponse body, boolean created) {
    }

    @SuppressWarnings("java:S107")
    public VirtualCardService(CardRepository cards, VirtualCardRepository virtualCards, CardLimitsRepository limits,
                              CardStatusHistoryRepository history, PanAllocator panAllocator,
                              CardNumberGenerator generator, CardCrypto crypto, VirtualCardProperties properties,
                              LimitsProperties limitsProperties, CardEventPublisher events, AccessPolicy access,
                              Clock clock) {
        this.cards = cards;
        this.virtualCards = virtualCards;
        this.limits = limits;
        this.history = history;
        this.panAllocator = panAllocator;
        this.generator = generator;
        this.crypto = crypto;
        this.properties = properties;
        this.limitsProperties = limitsProperties;
        this.events = events;
        this.access = access;
        this.clock = clock;
    }

    /**
     * Order of the checks: 404 unknown parent card, 403 not the caller's, then the Idempotency-Key (same
     * request again: the same card), then the rules (400) and the parent's state (409).
     */
    @Transactional
    public Creation create(CreateVirtualCardRequest request, UUID idempotencyKey, CallerIdentity caller) {
        Card parent = cards.lockById(request.parentCardId())
                .orElseThrow(() -> new CardNotFoundException(request.parentCardId()));
        access.checkCard(parent, caller);

        Optional<VirtualCard> existing = virtualCards.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), request);
        }

        checkRules(request, parent);

        Instant now = clock.instant();
        Instant validUntil = now.plus(Duration.ofHours(request.validityHours()));
        YearMonth expiry = YearMonth.from(validUntil.atZone(ZoneOffset.UTC));
        String pan = panAllocator.newUniquePan(properties.bin());
        String cvv = generator.generateCvv();

        Card card = cards.saveAndFlush(new Card(parent.getHolderId(), ProductType.VIRTUAL, crypto.encryptPan(pan),
                CardNumberGenerator.mask(pan), crypto.panHash(pan), crypto.cvvHmac(pan, cvv),
                expiry.getMonthValue(), expiry.getYear(), parent.getAccountId(), now));
        VirtualCard virtual = virtualCards.save(new VirtualCard(card.getId(), parent.getId(), request.singleUse(),
                request.maxAmountMinor(), request.merchantId(), validUntil, idempotencyKey, now));
        history.save(new CardStatusHistory(card.getId(), null, CardStatus.ACTIVE, caller.userId().toString(), now));
        CardLimits cardLimits = limits.save(new CardLimits(card.getId(), request.maxAmountMinor(),
                request.maxAmountMinor(), now));
        events.cardStatusChanged(card, cardLimits, null);

        log.info("Carte virtuelle créée id={} pan={} parent={} usageUnique={} jusqua={}",
                card.getId(), card.getPanMasked(), parent.getId(), request.singleUse(), validUntil);
        return new Creation(new VirtualCardResponse(CardResponse.from(card), VirtualCardResponse.Rules.from(virtual),
                pan, cvv), true);
    }

    /** Virtual cards whose validity is over and that are still ACTIVE or BLOCKED. */
    @Transactional(readOnly = true)
    public List<UUID> findExpired(Instant now) {
        return virtualCards.findExpiredCardIds(now, OPEN_STATUSES);
    }

    /**
     * Closes one virtual card whose validity is over: CLOSED, history (actor SYSTEM), card.status.changed.
     * Locks the card first, and checks again under the lock (the holder may have opposed it meanwhile).
     *
     * @return true if the card was closed now
     */
    @Transactional
    public boolean expire(UUID cardId, Instant now) {
        VirtualCard virtual = virtualCards.findById(cardId).orElse(null);
        if (virtual == null || virtual.getValidUntil().isAfter(now)) {
            return false;
        }
        Card card = cards.findForChangeById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        CardStatus from = card.getStatus();
        if (!card.expire()) {
            return false;
        }
        cards.flush();   // the new version is on the card: it becomes the event's sequence
        history.save(new CardStatusHistory(cardId, from, CardStatus.CLOSED, CardService.SYSTEM_ACTOR, now));
        events.cardStatusChanged(card, currentLimits(cardId, now), EXPIRY_REASON);
        log.info("Carte virtuelle expirée id={} pan={} {} -> CLOSED", cardId, card.getPanMasked(), from);
        return true;
    }

    private Creation replay(VirtualCard virtual, CreateVirtualCardRequest request) {
        if (!virtual.sameRequest(request.parentCardId(), request.singleUse(), request.maxAmountMinor(),
                request.merchantId(), request.validityHours())) {
            throw VirtualCardRefusedException.idempotencyKeyReused();
        }
        Card card = cards.findById(virtual.getCardId())
                .orElseThrow(() -> new CardNotFoundException(virtual.getCardId()));
        log.info("Carte virtuelle déjà créée avec cette Idempotency-Key id={}", card.getId());
        return new Creation(new VirtualCardResponse(CardResponse.from(card), VirtualCardResponse.Rules.from(virtual),
                null, null), false);
    }

    private void checkRules(CreateVirtualCardRequest request, Card parent) {
        if (request.validityHours() > properties.maxValidityHours()) {
            throw VirtualCardRefusedException.validityOutOfBounds(properties.maxValidityHours());
        }
        if (parent.getProductType() == ProductType.VIRTUAL) {
            throw VirtualCardRefusedException.parentIsVirtual();
        }
        if (parent.getStatus() != CardStatus.ACTIVE) {
            throw VirtualCardRefusedException.parentNotActive(parent.getStatus());
        }
        YearMonth thisMonth = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        if (thisMonth.isAfter(YearMonth.of(parent.getExpiryYear(), parent.getExpiryMonth()))) {
            throw VirtualCardRefusedException.parentExpired();
        }
        long parentDaily = currentLimits(parent.getId(), clock.instant()).getDailyLimitMinor();
        if (request.maxAmountMinor() > parentDaily) {
            throw VirtualCardRefusedException.amountAboveDailyLimit(parentDaily);
        }
    }

    private CardLimits currentLimits(UUID cardId, Instant now) {
        return limits.findById(cardId).orElseGet(() -> new CardLimits(cardId,
                limitsProperties.defaultDailyMinor(), limitsProperties.defaultMonthlyMinor(), now));
    }
}
