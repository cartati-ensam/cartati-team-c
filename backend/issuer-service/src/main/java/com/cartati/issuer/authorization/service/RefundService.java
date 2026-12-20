package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.config.ResponseTimeProperties;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.AccountClosure;
import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.LedgerEntryType;
import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.exception.AuthorizationNotFoundException;
import com.cartati.issuer.authorization.exception.RefundConflictException;
import com.cartati.issuer.authorization.exception.RefundRefusedException;
import com.cartati.issuer.authorization.exception.RefundRefusedException.Reason;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.repository.AccountClosureRepository;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.AuthorizationRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;

/**
 * Gives a payment back, in full or in several parts (CFL-110). Idempotent on refundId.
 *
 * <pre>
 * In ONE transaction:
 *     lock the authorization (two refunds of the same payment run one after the other)
 *     refundId already credited?  same data -> the same answer;  other data -> 409
 *     payment unknown                                  -> 404
 *     payment not AUTORISEE                            -> 409 INVALID_STATUS_TRANSITION
 *     other currency                                   -> 400
 *     refunds already made + amount above the payment  -> 409 REFUND_EXCEEDS_PAYMENT (the captured amount, if any)
 *     lock the account;  CLOSED                        -> see "closed account" below
 *     balance + amount, ledger REFUND (operation_id = refundId), event REFUND / REMBOURSEE
 * </pre>
 *
 * <p>The state of the CARD does not matter: an expired or closed virtual card has no account of its own, it pays
 * from the account of its parent card, and the money goes back there (CFL-130).
 *
 * <p>Closed account (CFL-130): a prepaid account closed by card-service (CFL-123), maybe the parent of a virtual
 * card. If its balance was moved to a current account (account_closures, TRANSFER), the refund goes to that account,
 * locked after the closed one: the money still reaches the same holder. Paid out in cash, or closed without a
 * record: 409 ACCOUNT_CLOSED, nothing credited, the money stays with the merchant.
 *
 * The ledger line is the record of the refund: no other table. The amount is checked by the merchant module too;
 * this second check means a mistake elsewhere can never create money here.
 *
 * <p>Accepted before and after the capture (CFL-159): a captured payment stays AUTORISEE here.
 *
 * <p>Not changed by a refund: the authorization (stays AUTORISEE), the hold (the money of the payment itself), and
 * daily_spend (the purchase took place, unlike a reversed one). The maximum balance of a prepaid card does not
 * apply: it is the cardholder's own money coming back.
 *
 * <p>A row locked for more than lock-timeout (CFL-89): REFUSEE + BANQUE_INDISPONIBLE, nothing credited nor
 * stored, so the same refundId can be sent again.
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private final AuthorizationRepository authorizations;
    private final AccountRepository accounts;
    private final AccountClosureRepository closures;
    private final LedgerEntryRepository ledger;
    private final CardOperationPublisher operations;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final String lockTimeout;

    @SuppressWarnings("java:S107")
    public RefundService(AuthorizationRepository authorizations, AccountRepository accounts,
                         AccountClosureRepository closures, LedgerEntryRepository ledger, CardOperationPublisher operations,
                         TransactionTemplate transaction, Clock clock, ResponseTimeProperties responseTime) {
        this.authorizations = authorizations;
        this.accounts = accounts;
        this.closures = closures;
        this.ledger = ledger;
        this.operations = operations;
        this.transaction = transaction;
        this.clock = clock;
        this.lockTimeout = responseTime.lockTimeout().toMillis() + "ms";
    }

    /** Credits the account once per refundId. */
    public RefundResponse refund(RefundRequest request) {
        try {
            transaction.executeWithoutResult(status -> {
                authorizations.limitLockWait(lockTimeout);
                creditOnce(request);
            });
        } catch (PessimisticLockingFailureException e) {
            log.warn("Remboursement non fait : compte occupé pendant plus de {} (refundId={})", lockTimeout,
                    request.refundId());
            return RefundResponse.accountBusy(request, clock.instant());
        } catch (DataIntegrityViolationException e) {
            // the same refundId was saved at the same moment for ANOTHER payment (the locks did not meet):
            // this credit is undone. Anything else is a real error.
            if (findRefund(request.refundId())
                    .filter(line -> !line.getTransactionId().equals(request.transactionId())).isPresent()) {
                throw new RefundConflictException();
            }
            throw e;
        }
        return RefundResponse.credited(request, clock.instant());
    }

    /** Runs inside the transaction: the payment and its account stay locked until commit. */
    private void creditOnce(RefundRequest request) {
        UUID transactionId = request.transactionId();
        Optional<Authorization> stored = authorizations.findByIdForUpdate(transactionId);

        Optional<LedgerEntry> already = findRefund(request.refundId());
        if (already.isPresent()) {
            if (!isSame(already.get(), stored, request)) {
                log.warn("refundId déjà utilisé pour un autre remboursement : 409");
                throw new RefundConflictException();
            }
            log.info("Remboursement en double : pas de second crédit (refundId={})", request.refundId());
            return;
        }

        Authorization payment = stored.orElseThrow(() -> new AuthorizationNotFoundException(transactionId));
        if (payment.getStatus() != AuthorizationStatus.AUTORISEE) {
            throw refused(Reason.PAYMENT_NOT_APPROVED, transactionId);
        }
        if (!request.currency().equals(payment.getCurrency())) {
            throw refused(Reason.OTHER_CURRENCY, transactionId);
        }
        // CFL-159: once captured, at most what the merchant really received
        long paid = ledger.findByOperationIdAndEntryType(transactionId, LedgerEntryType.CAPTURE)
                .map(LedgerEntry::getAmountCents)
                .orElse(payment.getAmountCents());
        long refundable = paid - ledger.sumRefunded(transactionId);
        if (request.amountMinor() > refundable) {
            throw refused(Reason.EXCEEDS_PAYMENT, transactionId);
        }
        Account account = accounts.findByIdForUpdate(payment.getAccountId()).orElseThrow();
        if (account.isClosed()) {
            account = accountItWasMovedTo(account).orElseThrow(() -> refused(Reason.ACCOUNT_CLOSED, transactionId));
            log.info("Compte du paiement fermé : remboursement versé sur le compte qui a reçu son solde (accountId={})",
                    account.getId());
        }

        Money amount = Money.ofMinor(request.amountMinor(), request.currency());
        Instant now = clock.instant();
        account.deposit(amount);
        // saveAndFlush: a refundId saved at the same moment fails HERE (UNIQUE), and everything rolls back
        LedgerEntry refund = ledger.saveAndFlush(
                LedgerEntry.refund(account.getId(), transactionId, request.refundId(), amount, now));
        operations.paymentRefunded(payment, refund, account);
        log.info("Remboursement crédité : refundId={} montant={} centimes", request.refundId(), amount.amountMinor());
    }

    /** CFL-130: the open current account that received the balance of this closed account, locked. */
    private Optional<Account> accountItWasMovedTo(Account closed) {
        return closures.findById(closed.getId())
                .filter(closure -> closure.getPayout() == AccountClosure.Payout.TRANSFER)
                .flatMap(closure -> accounts.findByIdForUpdate(closure.getTargetAccountId()))
                .filter(target -> !target.isClosed());
    }

    private Optional<LedgerEntry> findRefund(UUID refundId) {
        return ledger.findByOperationIdAndEntryType(refundId, LedgerEntryType.REFUND);
    }

    /** The ledger has no currency: a refund is always in the one of its payment. */
    private static boolean isSame(LedgerEntry refund, Optional<Authorization> payment, RefundRequest request) {
        return refund.getTransactionId().equals(request.transactionId())
                && refund.getAmountCents() == request.amountMinor()
                && payment.map(Authorization::getCurrency).filter(request.currency()::equals).isPresent();
    }

    private static RefundRefusedException refused(Reason reason, UUID transactionId) {
        log.warn("Remboursement refusé : {}", reason);
        return new RefundRefusedException(reason, transactionId);
    }
}
