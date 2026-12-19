package com.cartati.card.service;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardCheckResult;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;
import com.cartati.card.domain.VirtualCard;
import com.cartati.card.dto.CardVerificationRequest;
import com.cartati.card.dto.CardVerificationResponse;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.VirtualCardRepository;

/**
 * The live card check called by issuer-service for every authorization (CFL-73,
 * contracts/issuer-card.yaml). Read-only: it changes nothing in card_db, so calling it twice with the
 * same transactionId is harmless.
 *
 * <p>Checks, in this order, the first failure wins:
 * <ol>
 *   <li>the card exists (lookup by pan_hash)</li>
 *   <li>its status is ACTIVE (BLOCKED, OPPOSED, CLOSED otherwise)</li>
 *   <li>it has not expired</li>
 *   <li>the expiry sent is the card's expiry</li>
 *   <li>the CVV, when sent, matches cvv_hmac</li>
 *   <li>VIRTUAL card only (CFL-128): still valid (valid_until), not already used if single use, amount not
 *       above its maximum, right merchant if it is locked to one</li>
 * </ol>
 * One exception to this order: a VIRTUAL card closed by the expiry job answers VIRTUAL_EXPIRED, not CLOSED,
 * so the customer gets "carte expirée" (the true reason) rather than "carte bloquée".
 */
@Service
public class CardVerificationService {

    private static final Logger log = LoggerFactory.getLogger(CardVerificationService.class);

    private final CardRepository cards;
    private final VirtualCardRepository virtualCards;
    private final CardCrypto crypto;
    private final Clock clock;

    public CardVerificationService(CardRepository cards, VirtualCardRepository virtualCards, CardCrypto crypto,
                                   Clock clock) {
        this.cards = cards;
        this.virtualCards = virtualCards;
        this.crypto = crypto;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CardVerificationResponse verify(CardVerificationRequest request) {
        Instant now = clock.instant();
        Optional<Card> found = cards.findByPanHash(crypto.panHash(request.pan()));
        if (found.isEmpty()) {
            log.info("Vérification carte result={}", CardCheckResult.UNKNOWN_CARD);
            return CardVerificationResponse.unknown(request.transactionId(), now);
        }
        Card card = found.get();
        VirtualCard virtual = card.getProductType() == ProductType.VIRTUAL
                ? virtualCards.findById(card.getId()).orElse(null)
                : null;
        CardCheckResult result = check(card, virtual, request, now);
        log.info("Vérification carte cardId={} pan={} result={}", card.getId(), card.getPanMasked(), result);
        return CardVerificationResponse.of(request.transactionId(), result, card, now,
                virtual == null ? null : virtual.isSingleUse());
    }

    private CardCheckResult check(Card card, VirtualCard virtual, CardVerificationRequest request, Instant now) {
        if (virtual != null && card.getStatus() == CardStatus.CLOSED && virtual.isExpiredAt(now)) {
            return CardCheckResult.VIRTUAL_EXPIRED;
        }
        CardCheckResult result = checkCard(card, request, YearMonth.from(now.atZone(ZoneOffset.UTC)));
        if (result != CardCheckResult.OK || virtual == null) {
            return result;
        }
        CardCheckResult virtualResult = virtual.check(request.amountMinor(), request.merchantId(), now);
        return virtualResult == null ? CardCheckResult.OK : virtualResult;
    }

    private CardCheckResult checkCard(Card card, CardVerificationRequest request, YearMonth thisMonth) {
        switch (card.getStatus()) {
            case BLOCKED:
                return CardCheckResult.BLOCKED;
            case OPPOSED:
                return CardCheckResult.OPPOSED;
            case CLOSED:
                return CardCheckResult.CLOSED;
            case ACTIVE:
            default:
                break;
        }
        YearMonth cardExpiry = YearMonth.of(card.getExpiryYear(), card.getExpiryMonth());
        if (thisMonth.isAfter(cardExpiry)) {   // a card is valid until the last day of its expiry month
            return CardCheckResult.EXPIRED;
        }
        if (!cardExpiry.equals(parseExpiry(request.expiry()))) {
            return CardCheckResult.EXPIRY_MISMATCH;
        }
        if (request.cvv() != null && !crypto.cvvMatches(request.pan(), request.cvv(), card.getCvvHmac())) {
            return CardCheckResult.CVV_MISMATCH;
        }
        return CardCheckResult.OK;
    }

    /** "MM/YY" (already validated by the request) → a YearMonth in the 2000s. */
    static YearMonth parseExpiry(String mmYy) {
        int month = Integer.parseInt(mmYy.substring(0, 2));
        int year = 2000 + Integer.parseInt(mmYy.substring(3, 5));
        return YearMonth.of(year, month);
    }
}
