package com.cartati.card.service;

import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.domain.ProductType;
import com.cartati.card.domain.WalletProvision;
import com.cartati.card.dto.WalletResponse;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.WalletRefusedException;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.WalletProvisionRepository;

/**
 * The mobile wallet (CFL-133, bonus). A card in the wallet = one token in the vault of fraud-service (P4 Safia)
 * + one ACTIVE row in wallet_provisions. One phone per card: adding it again (new phone) revokes the old token.
 *
 * <p>The HTTP call to fraud-service is never made inside a database transaction (it would hold the card lock for
 * up to a second). The transactions are explicit ({@link TransactionTemplate}), so none depends on a proxy.
 *
 * <p>Payments: the switch turns the token back into the number and the card check (CFL-73) still refuses a blocked
 * or opposed card. An opposition also revokes the token, because it is final.
 */
@Service
public class WalletService {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);

    private final CardRepository cards;
    private final WalletProvisionRepository provisions;
    private final AccessPolicy access;
    private final CardCrypto crypto;
    private final TokenVault vault;
    private final TransactionTemplate tx;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public WalletService(CardRepository cards, WalletProvisionRepository provisions, AccessPolicy access,
                         CardCrypto crypto, TokenVault vault, PlatformTransactionManager transactions, Clock clock) {
        this.cards = cards;
        this.provisions = provisions;
        this.access = access;
        this.crypto = crypto;
        this.vault = vault;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /**
     * Adds the card to the caller's phone. Only its holder; the card must be a physical card, active and not expired.
     * 1. checks and reads the number (read-only transaction), 2. asks fraud-service for a token (no transaction),
     * 3. under the card lock: checks again, revokes the previous provision, saves the new one. If step 3 fails, the
     * token just created is revoked, so no usable token is left without a row.
     */
    public WalletResponse add(UUID cardId, String deviceId, CallerIdentity caller) {
        String pan = tx.execute(status -> {
            Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
            access.checkOwner(card, caller);
            checkCanBeAdded(card);
            return crypto.decryptPan(card.getPanEncrypted());
        });
        TokenVault.CreatedToken created = vault.create(cardId, pan, deviceId);
        Saved saved;
        try {
            saved = tx.execute(status -> {
                Card card = cards.lockById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
                checkCanBeAdded(card);   // blocked or opposed during the call: refused
                List<String> previous = revokeActiveRows(cardId);
                provisions.save(new WalletProvision(cardId, created.token(), clock.instant()));
                return new Saved(card.getPanMasked(), previous);
            });
        } catch (RuntimeException e) {
            vault.revokeQuietly(created.token());
            throw e;
        }
        saved.previousTokens().forEach(vault::revokeQuietly);
        log.info("Carte ajoutée au portefeuille id={} pan={}", cardId, saved.maskedPan());
        return new WalletResponse(cardId, saved.maskedPan(), created.token(), created.expiresAt());
    }

    /** Removes the card from the wallet. Idempotent: nothing in the wallet is not an error. Only its holder. */
    public void remove(UUID cardId, CallerIdentity caller) {
        List<String> revoked = tx.execute(status -> {
            Card card = cards.lockById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
            access.checkOwner(card, caller);
            return revokeActiveRows(cardId);
        });
        revoked.forEach(vault::revokeQuietly);
        if (!revoked.isEmpty()) {
            log.info("Carte retirée du portefeuille id={}", cardId);
        }
    }

    /**
     * Called inside the transaction of an opposition (CardControlService): the rows are revoked with the status
     * change, and fraud-service is told only once that transaction has committed.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeOnOpposition(UUID cardId) {
        List<String> revoked = revokeActiveRows(cardId);
        if (revoked.isEmpty()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                revoked.forEach(vault::revokeQuietly);
            }
        });
    }

    private List<String> revokeActiveRows(UUID cardId) {
        List<WalletProvision> active = provisions.findByCardIdAndStatus(cardId, WalletProvision.ACTIVE);
        active.forEach(WalletProvision::revoke);
        return active.stream().map(WalletProvision::getTokenRef).toList();
    }

    private void checkCanBeAdded(Card card) {
        if (card.getProductType() == ProductType.VIRTUAL) {
            throw WalletRefusedException.virtualCard();
        }
        if (card.getStatus() != CardStatus.ACTIVE) {
            throw WalletRefusedException.notActive(card.getStatus());
        }
        YearMonth thisMonth = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        if (thisMonth.isAfter(YearMonth.of(card.getExpiryYear(), card.getExpiryMonth()))) {
            throw WalletRefusedException.expired();
        }
    }

    private record Saved(String maskedPan, List<String> previousTokens) {
    }
}
