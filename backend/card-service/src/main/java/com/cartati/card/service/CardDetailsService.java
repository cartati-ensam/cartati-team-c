package com.cartati.card.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardDetailView;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.HolderECode;
import com.cartati.card.dto.CardDetailsResponse;
import com.cartati.card.dto.ECodeStatusResponse;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.ECodeException;
import com.cartati.card.repository.CardDetailViewRepository;
import com.cartati.card.repository.CardHolderRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.HolderECodeRepository;

/**
 * CFL-167: the holder sees the full details of his own card (number, expiry, CVV) after typing his e-code.
 * The cahier allows the full number "chez l'émetteur" (§8): the cardholder app is the issuer's channel.
 *
 * <ul>
 *   <li><b>E-code</b>: 6 digits chosen by the holder, kept as a BCrypt hash only. 5 wrong tries in a row lock it;
 *       an AGENT or ADMIN resets it at the counter without ever seeing it, and the holder chooses a new one.</li>
 *   <li><b>CVV</b>: never stored. It is computed again from the number and expiry ({@link CardCrypto#derivedCvv}).
 *       A card issued before CFL-167 has a random CVV: {@link CardCrypto#cvvOf} finds that same CVV again. The card is
 *       never changed, so its CVV is the same at every display.</li>
 *   <li><b>Who</b>: the card's own holder only, never staff (same rule as the wallet). Each display is recorded
 *       in card_detail_views.</li>
 * </ul>
 *
 * A wrong e-code must still be counted when the answer is an error, so the check runs in an explicit
 * {@link TransactionTemplate} that commits the counter BEFORE the exception is thrown (a {@code @Transactional}
 * method would roll the counter back with the exception). The e-code row is locked during the check, so tries
 * sent at the same time cannot get past the limit.
 * Never logged: the e-code, the number, the CVV.
 */
@Service
public class CardDetailsService {

    private static final Logger log = LoggerFactory.getLogger(CardDetailsService.class);
    private static final Pattern SIX_DIGITS = Pattern.compile("^[0-9]{6}$");
    private static final Set<String> SEQUENCES = Set.of("012345", "123456", "234567", "345678", "456789",
            "987654", "876543", "765432", "654321", "543210");

    private final CardRepository cards;
    private final CardHolderRepository holders;
    private final HolderECodeRepository ecodes;
    private final CardDetailViewRepository views;
    private final CardCrypto crypto;
    private final AccessPolicy access;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();

    @SuppressWarnings("java:S107")
    public CardDetailsService(CardRepository cards, CardHolderRepository holders, HolderECodeRepository ecodes,
                              CardDetailViewRepository views, CardCrypto crypto, AccessPolicy access,
                              PlatformTransactionManager transactionManager, Clock clock) {
        this.cards = cards;
        this.holders = holders;
        this.ecodes = ecodes;
        this.views = views;
        this.crypto = crypto;
        this.access = access;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Whether the logged-in holder has an e-code, and whether it is locked. */
    public ECodeStatusResponse status(UUID userId) {
        CardHolder holder = holderOf(userId);
        return ecodes.findById(holder.getId())
                .map(e -> new ECodeStatusResponse(true, e.isLocked()))
                .orElse(new ECodeStatusResponse(false, false));
    }

    /** The holder chooses his e-code, once. Changing it means asking the agency to reset it first. */
    public void create(UUID userId, String code) {
        checkFormat(code);
        CardHolder holder = holderOf(userId);
        String hash = encoder.encode(code);   // BCrypt is slow on purpose: done before the transaction
        tx.executeWithoutResult(status -> {
            if (ecodes.existsById(holder.getId())) {
                throw ECodeException.alreadySet();
            }
            ecodes.saveAndFlush(new HolderECode(holder.getId(), hash, clock.instant()));
        });
        log.info("E-code créé holderId={}", holder.getId());
    }

    /**
     * Staff resets a holder's e-code (forgotten or locked): the row is deleted and the holder chooses a new one.
     * AGENT or ADMIN only; they never see any code. Nothing to reset is not an error.
     */
    public void reset(UUID holderId, CallerIdentity caller) {
        access.requireStaff(caller);
        if (!holders.existsById(holderId)) {
            throw new CardHolderNotFoundException(holderId);
        }
        tx.executeWithoutResult(status -> ecodes.findById(holderId).ifPresent(ecodes::delete));
        log.info("E-code réinitialisé holderId={} par={}", holderId, caller.userId());
    }

    /**
     * The full details of the card, after the right e-code. Order of the checks: 404 unknown card, 403 not the
     * caller's card (staff included), 409 card opposed or closed, 409 no e-code yet, 423 locked, 422 wrong code.
     */
    public CardDetailsResponse reveal(UUID cardId, String code, CallerIdentity caller) {
        Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        access.checkOwner(card, caller);
        if (card.getStatus() == CardStatus.OPPOSED || card.getStatus() == CardStatus.CLOSED) {
            throw ECodeException.cardNotActive(card.getStatus());
        }
        CardHolder holder = holders.findById(card.getHolderId())
                .orElseThrow(() -> new CardHolderNotFoundException(card.getHolderId()));

        Check check = tx.execute(status -> checkCode(holder.getId(), code, card.getId(), caller.userId()));
        switch (check.result()) {
            case NOT_SET -> throw ECodeException.notSet();
            case LOCKED -> {
                log.info("E-code bloqué holderId={}", holder.getId());
                throw ECodeException.locked();
            }
            case WRONG -> {
                log.info("E-code incorrect holderId={} restants={}", holder.getId(), check.remaining());
                throw check.remaining() == 0 ? ECodeException.locked() : ECodeException.invalid(check.remaining());
            }
            case OK -> {
                // the switch only falls through to the display for a right code
            }
        }

        String pan = crypto.decryptPan(card.getPanEncrypted());
        String cvv = crypto.cvvOf(pan, card.getExpiryMonth(), card.getExpiryYear(), card.getCvvHmac()).orElse(null);
        boolean cvvAvailable = cvv != null;
        log.info("Données de carte affichées cardId={} pan={} cvvDisponible={}", card.getId(), card.getPanMasked(),
                cvvAvailable);
        return new CardDetailsResponse(card.getId(), pan,
                String.format("%02d/%02d", card.getExpiryMonth(), card.getExpiryYear() % 100),
                cvv, cvvAvailable, holderName(holder));
    }

    /** Runs inside the transaction: counts the try, records the display on success. */
    private Check checkCode(UUID holderId, String code, UUID cardId, UUID viewer) {
        HolderECode ecode = ecodes.lockByHolderId(holderId).orElse(null);
        if (ecode == null) {
            return new Check(Result.NOT_SET, 0);
        }
        if (ecode.isLocked()) {
            return new Check(Result.LOCKED, 0);
        }
        Instant now = clock.instant();
        if (code == null || !SIX_DIGITS.matcher(code).matches() || !encoder.matches(code, ecode.getCodeHash())) {
            ecode.registerFailure(now);
            return new Check(Result.WRONG, ecode.remainingAttempts());
        }
        ecode.registerSuccess(now);
        views.save(new CardDetailView(cardId, viewer, now));
        return new Check(Result.OK, ecode.remainingAttempts());
    }

    private CardHolder holderOf(UUID userId) {
        return holders.findByUserId(userId).orElseThrow(() -> CardHolderNotFoundException.forUser(userId));
    }

    private static void checkFormat(String code) {
        if (code == null || !SIX_DIGITS.matcher(code).matches()) {
            throw ECodeException.badFormat();
        }
        if (code.chars().distinct().count() == 1 || SEQUENCES.contains(code)) {
            throw ECodeException.tooSimple();
        }
    }

    private static String holderName(CardHolder holder) {
        String first = holder.getFirstName() == null ? "" : holder.getFirstName().trim();
        String last = holder.getLastName() == null ? "" : holder.getLastName().trim();
        String name = (first + " " + last).trim();
        return name.isEmpty() ? null : name;
    }

    private enum Result { OK, WRONG, LOCKED, NOT_SET }

    private record Check(Result result, int remaining) {
    }
}
