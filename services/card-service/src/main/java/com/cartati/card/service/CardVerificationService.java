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
import com.cartati.card.dto.CardVerificationRequest;
import com.cartati.card.dto.CardVerificationResponse;
import com.cartati.card.repository.CardRepository;

/**
 * The live card check called by issuer-auth-service for every authorization (CFL-73,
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
 * </ol>
 * Virtual-card rules come with CFL-128.
 */
@Service
public class CardVerificationService {

    private static final Logger log = LoggerFactory.getLogger(CardVerificationService.class);

    private final CardRepository cards;
    private final CardCrypto crypto;
    private final Clock clock;

    public CardVerificationService(CardRepository cards, CardCrypto crypto, Clock clock) {
        this.cards = cards;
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
        CardCheckResult result = check(card, request, YearMonth.from(now.atZone(ZoneOffset.UTC)));
        log.info("Vérification carte cardId={} pan={} result={}", card.getId(), card.getPanMasked(), result);
        return CardVerificationResponse.of(request.transactionId(), result, card, now);
    }

    private CardCheckResult check(Card card, CardVerificationRequest request, YearMonth thisMonth) {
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
