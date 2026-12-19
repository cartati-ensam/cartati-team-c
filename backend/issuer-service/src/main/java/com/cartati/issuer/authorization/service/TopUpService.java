package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.AccountType;
import com.cartati.issuer.authorization.domain.CardSnapshot;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.Topup;
import com.cartati.issuer.authorization.dto.TopUpRequest;
import com.cartati.issuer.authorization.dto.TopUpResponse;
import com.cartati.issuer.authorization.exception.AccountAccessDeniedException;
import com.cartati.issuer.authorization.exception.AccountNotFoundException;
import com.cartati.issuer.authorization.exception.CardAccessDeniedException;
import com.cartati.issuer.authorization.exception.CardNotFoundException;
import com.cartati.issuer.authorization.exception.TopUpConflictException;
import com.cartati.issuer.authorization.exception.TopUpRefusedException;
import com.cartati.issuer.authorization.exception.TopUpRefusedException.Reason;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;
import com.cartati.issuer.authorization.repository.TopupRepository;

/**
 * Top-up of a prepaid card from a current account of the same cardholder (CFL-121, ISS-03).
 *
 * <pre>
 * In ONE transaction:
 *     card unknown -> 404
 *     lock both accounts, the smaller id first (two crossed top-ups cannot block each other)
 *     one of them unknown -> 404;  not the caller's -> 403
 *     Idempotency-Key already used?  same top-up -> the accounts as they are now;  another one -> 409
 *     source not a current account, card not prepaid -> 400
 *     one of them CLOSED                             -> 422 ACCOUNT_CLOSED
 *     amount above the source's available money      -> 422 INSUFFICIENT_FUNDS
 *     prepaid balance + amount above the card's max  -> 422 MAX_BALANCE_EXCEEDED (also when the max is unknown)
 *     source − amount, prepaid + amount, one topups row, two ledger lines, one event TOPUP / CREDITEE
 * </pre>
 *
 * The key is looked up AFTER the locks: the same top-up sent twice at once waits here, then finds the first one
 * instead of being refused because the money has already left the source.
 *
 * <p>The limit depends on the identification level (anonymous / verified). card-service knows the level; the
 * issuer only receives the resulting maxBalanceMinor, with card.status.changed.
 */
@Service
public class TopUpService {

    private static final Logger log = LoggerFactory.getLogger(TopUpService.class);

    private final AccountRepository accounts;
    private final CardSnapshotRepository cardSnapshots;
    private final TopupRepository topups;
    private final LedgerEntryRepository ledger;
    private final CardOperationPublisher operations;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public TopUpService(AccountRepository accounts, CardSnapshotRepository cardSnapshots, TopupRepository topups,
                        LedgerEntryRepository ledger, CardOperationPublisher operations,
                        TransactionTemplate transaction, Clock clock) {
        this.accounts = accounts;
        this.cardSnapshots = cardSnapshots;
        this.topups = topups;
        this.ledger = ledger;
        this.operations = operations;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Moves the money once per Idempotency-Key ({@code topupId}) and answers both amounts. */
    public TopUpResponse topUp(UUID userId, UUID cardId, UUID topupId, TopUpRequest request) {
        Money amount = Money.ofMinor(request.amountMinor(), request.currency());
        try {
            return transaction.execute(status ->
                    moveOnce(userId, cardId, topupId, request.sourceAccountId(), amount));
        } catch (DataIntegrityViolationException e) {
            // The same key was saved at the same moment for OTHER accounts (the locks did not meet): this top-up
            // is undone. Anything else is a real error.
            if (topups.findById(topupId).filter(saved -> !saved.isFor(cardId, request.sourceAccountId(), amount))
                    .isPresent()) {
                throw new TopUpConflictException();
            }
            throw e;
        }
    }

    /** Runs inside the transaction: both accounts stay locked until commit. */
    private TopUpResponse moveOnce(UUID userId, UUID cardId, UUID topupId, UUID sourceId, Money amount) {
        CardSnapshot card = cardSnapshots.findById(cardId).orElseThrow(CardNotFoundException::new);
        UUID prepaidId = card.getAccountId();

        boolean sourceFirst = sourceId.compareTo(prepaidId) <= 0;
        Optional<Account> first = accounts.findByIdForUpdate(sourceFirst ? sourceId : prepaidId);
        Optional<Account> second = accounts.findByIdForUpdate(sourceFirst ? prepaidId : sourceId);
        Account prepaid = (sourceFirst ? second : first).orElseThrow(CardNotFoundException::new);
        Account source = (sourceFirst ? first : second).orElseThrow(() -> new AccountNotFoundException(sourceId));

        if (!prepaid.isOwnedBy(userId)) {
            log.warn("Recharge refusée : la carte {} n'appartient pas à l'utilisateur", cardId);
            throw new CardAccessDeniedException();
        }
        if (!source.isOwnedBy(userId)) {
            log.warn("Recharge refusée : le compte source {} n'appartient pas à l'utilisateur", sourceId);
            throw new AccountAccessDeniedException();
        }

        Optional<Topup> already = topups.findById(topupId);
        if (already.isPresent()) {
            if (!already.get().isFor(cardId, sourceId, amount)) {
                log.warn("Idempotency-Key déjà utilisée pour une autre recharge : 409");
                throw new TopUpConflictException();
            }
            log.info("Recharge en double : pas de second crédit (topupId={})", topupId);
            return TopUpResponse.of(already.get(), prepaid, source);
        }

        refusalOf(card, prepaid, source, amount).ifPresent(reason -> {
            log.warn("Recharge refusée : {} (cardId={})", reason, cardId);
            throw new TopUpRefusedException(reason);
        });

        // microseconds, like PostgreSQL: a retry answers exactly the same createdAt
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        source.withdraw(amount);
        prepaid.deposit(amount);
        // saveAndFlush: a key saved at the same moment fails HERE (primary key), and everything rolls back
        Topup topup = topups.saveAndFlush(Topup.record(topupId, cardId, sourceId, prepaidId, amount, now));
        ledger.save(LedgerEntry.topupDebit(sourceId, topupId, amount, now));
        ledger.save(LedgerEntry.topup(prepaidId, topupId, amount, now));
        operations.cardToppedUp(topup, prepaid);
        log.info("Recharge enregistrée : topupId={} cardId={} montant={} centimes", topupId, cardId,
                amount.amountMinor());
        return TopUpResponse.of(topup, prepaid, source);
    }

    /** The first rule the top-up breaks, if any. */
    private static Optional<Reason> refusalOf(CardSnapshot card, Account prepaid, Account source, Money amount) {
        if (prepaid.getAccountType() != AccountType.PREPAID) {
            return Optional.of(Reason.CARD_NOT_PREPAID);
        }
        if (source.getAccountType() != AccountType.CHECKING) {
            return Optional.of(Reason.SOURCE_NOT_CHECKING);
        }
        if (prepaid.isClosed() || source.isClosed()) {
            return Optional.of(Reason.ACCOUNT_CLOSED);
        }
        if (!source.canPay(amount)) {
            return Optional.of(Reason.INSUFFICIENT_FUNDS);
        }
        if (card.getMaxBalanceCents() == null) {
            return Optional.of(Reason.MAX_BALANCE_UNKNOWN);
        }
        if (prepaid.balance().plus(amount).amountMinor() > card.getMaxBalanceCents()) {
            return Optional.of(Reason.MAX_BALANCE_EXCEEDED);
        }
        return Optional.empty();
    }
}
