package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.AccountClosure;
import com.cartati.issuer.authorization.domain.AccountType;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.dto.CloseAccountRequest;
import com.cartati.issuer.authorization.dto.CloseAccountResponse;
import com.cartati.issuer.authorization.exception.AccountClosureRefusedException;
import com.cartati.issuer.authorization.exception.AccountClosureRefusedException.Reason;
import com.cartati.issuer.authorization.exception.AccountNotFoundException;
import com.cartati.issuer.authorization.repository.AccountClosureRepository;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;

/**
 * Closing a prepaid account and paying out its balance (CFL-123, contract issuer-service.provides-to.card-service).
 * Called by card-service BEFORE it closes the card: once this answers 200, every payment on the account is refused.
 *
 * <pre>
 * In ONE transaction:
 *     lock the prepaid account and the receiving one, the smaller id first (like a top-up: no deadlock)
 *     prepaid account unknown                      -> 404
 *     already closed here                          -> the first answer again, nothing moves (idempotent)
 *     receiving account unknown                    -> 404
 *     not a prepaid account                        -> 422 ACCOUNT_NOT_PREPAID
 *     a payment not captured yet (hold > 0)        -> 409 HOLD_PENDING
 *     receiving account of another holder          -> 422 TARGET_NOT_SAME_OWNER
 *     receiving account the same, not CHECKING, closed, other currency -> 422 TARGET_NOT_ALLOWED
 *     balance -> 0, CLOSED, one account_closures row, ledger CLOSURE_PAYOUT (+ CLOSURE_CREDIT for a transfer)
 * </pre>
 *
 * Nothing is paid out twice: the second call waits for the lock of the first, then finds its row. No event
 * card.operation.recorded: the contract has none, and card-service closes the card right after.
 */
@Service
public class AccountClosureService {

    private static final Logger log = LoggerFactory.getLogger(AccountClosureService.class);

    private final AccountRepository accounts;
    private final AccountClosureRepository closures;
    private final LedgerEntryRepository ledger;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public AccountClosureService(AccountRepository accounts, AccountClosureRepository closures,
                                 LedgerEntryRepository ledger, TransactionTemplate transaction, Clock clock) {
        this.accounts = accounts;
        this.closures = closures;
        this.ledger = ledger;
        this.transaction = transaction;
        this.clock = clock;
    }

    public CloseAccountResponse close(UUID accountId, CloseAccountRequest request) {
        return transaction.execute(status -> closeOnce(accountId, request.cardId(), request.targetAccountId()));
    }

    /** Runs inside the transaction: both accounts stay locked until commit. */
    private CloseAccountResponse closeOnce(UUID accountId, UUID cardId, UUID targetId) {
        Optional<Account> prepaidFound;
        Optional<Account> targetFound;
        if (targetId == null || targetId.equals(accountId)) {
            prepaidFound = accounts.findByIdForUpdate(accountId);
            targetFound = Optional.empty();
        } else if (accountId.compareTo(targetId) < 0) {
            prepaidFound = accounts.findByIdForUpdate(accountId);
            targetFound = accounts.findByIdForUpdate(targetId);
        } else {
            targetFound = accounts.findByIdForUpdate(targetId);
            prepaidFound = accounts.findByIdForUpdate(accountId);
        }
        Account prepaid = prepaidFound.orElseThrow(() -> new AccountNotFoundException(accountId));

        Optional<AccountClosure> already = closures.findById(accountId);
        if (already.isPresent()) {
            log.info("Compte déjà fermé : même réponse, rien n'est versé (accountId={})", accountId);
            return CloseAccountResponse.of(already.get());
        }

        Account target = null;
        if (targetId != null && !targetId.equals(accountId)) {
            target = targetFound.orElseThrow(() -> new AccountNotFoundException(targetId));
        }
        refusalOf(prepaid, target, targetId).ifPresent(reason -> {
            log.warn("Fermeture refusée : {} (accountId={} cardId={})", reason, accountId, cardId);
            throw new AccountClosureRefusedException(reason);
        });

        // microseconds, like PostgreSQL: a retry answers exactly the same closedAt
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Money paidOut = prepaid.closeAndPayOut();
        if (paidOut.isPositive()) {
            ledger.save(LedgerEntry.closurePayout(accountId, paidOut, now));
            if (target != null) {
                target.deposit(paidOut);
                ledger.save(LedgerEntry.closureCredit(targetId, accountId, paidOut, now));
            }
        }
        AccountClosure closure = closures.saveAndFlush(AccountClosure.record(accountId, cardId, paidOut, targetId,
                now));
        log.info("Compte prépayé fermé : accountId={} cardId={} versé={} centimes ({})", accountId, cardId,
                paidOut.amountMinor(), closure.getPayout());
        return CloseAccountResponse.of(closure);
    }

    /** The first rule the closing breaks, if any. {@code target} is null for cash. */
    private static Optional<Reason> refusalOf(Account prepaid, Account target, UUID targetId) {
        if (prepaid.getAccountType() != AccountType.PREPAID) {
            return Optional.of(Reason.ACCOUNT_NOT_PREPAID);
        }
        if (prepaid.isClosed()) {
            return Optional.of(Reason.ACCOUNT_CLOSED);
        }
        if (prepaid.hold().isPositive()) {
            return Optional.of(Reason.HOLD_PENDING);
        }
        if (prepaid.getId().equals(targetId)) {
            return Optional.of(Reason.TARGET_NOT_ALLOWED);
        }
        if (target == null) {
            return Optional.empty();
        }
        if (!target.getOwnerUserId().equals(prepaid.getOwnerUserId())) {
            return Optional.of(Reason.TARGET_NOT_SAME_OWNER);
        }
        if (target.getAccountType() != AccountType.CHECKING || target.isClosed()
                || !target.holds(prepaid.getCurrency())) {
            return Optional.of(Reason.TARGET_NOT_ALLOWED);
        }
        return Optional.empty();
    }
}
