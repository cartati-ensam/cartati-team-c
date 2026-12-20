package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.config.HoldProperties;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.LedgerEntryType;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.AuthorizationRepository;
import com.cartati.issuer.authorization.repository.DailySpendRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;

/**
 * The end of a reservation (CFL-159). An approved payment only reserves its money: here it is really debited, or
 * given back when the merchant never captured it.
 *
 * <pre>
 *   payment of 200               balance  hold   available
 *   approved                        1000   200         800
 *   captured 200 (settleCapture)     800     0         800    ledger CAPTURE 200
 *   captured 150 (settleCapture)     850     0         850    ledger CAPTURE 150 + RELEASE 50
 *   never captured (releaseExpired) 1000     0        1000    ledger RELEASE 200, the payment becomes ANNULEE
 * </pre>
 *
 * A captured payment stays AUTORISEE, so it can be refunded. Released money no longer uses the limits of the card,
 * like a reversal. Event card.operation.recorded: REVERSAL / ANNULEE with the released amount. Nothing for the
 * captured amount: the payment is already in the history and the available money does not move (agreed with P6).
 *
 * <p>Each payment has its OWN transaction, even if the caller has one open (REQUIRES_NEW): an account is locked for
 * a moment only, never for a whole clearing file. Otherwise the payments of the evening would wait, then be
 * refused. Lock order as everywhere: the authorization, then its account.
 */
@Service
public class HoldService {

    private static final Logger log = LoggerFactory.getLogger(HoldService.class);

    /** The answer to a capture. Everything after ALREADY_SETTLED is refused: nothing moved, to be reported. */
    public enum Settlement {
        SETTLED,
        /** The same capture was settled before (file read again): nothing moved. */
        ALREADY_SETTLED,
        UNKNOWN_PAYMENT,
        /** Refused, or still waiting for its one-time code: nothing was reserved. */
        NOT_APPROVED,
        REVERSED,
        /** Never captured in time: the money was given back (cartati.issuer.hold-expiry). */
        RELEASED,
        ABOVE_AUTHORIZED_AMOUNT,
        OTHER_CURRENCY,
        /** Settled before, with another amount. */
        OTHER_AMOUNT;

        public boolean isRefused() {
            return this != SETTLED && this != ALREADY_SETTLED;
        }
    }

    private final AuthorizationRepository authorizations;
    private final AccountRepository accounts;
    private final LedgerEntryRepository ledger;
    private final DailySpendRepository dailySpend;
    private final CardOperationPublisher operations;
    private final HoldProperties properties;
    private final TransactionTemplate ownTransaction;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public HoldService(AuthorizationRepository authorizations, AccountRepository accounts,
                       LedgerEntryRepository ledger, DailySpendRepository dailySpend,
                       CardOperationPublisher operations, HoldProperties properties,
                       PlatformTransactionManager transactions, Clock clock) {
        this.authorizations = authorizations;
        this.accounts = accounts;
        this.ledger = ledger;
        this.dailySpend = dailySpend;
        this.operations = operations;
        this.properties = properties;
        this.ownTransaction = new TransactionTemplate(transactions);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * One CAPTURE line of the clearing file, called by the reconciliation module. Idempotent on transactionId:
     * the same file can be read again. Call it outside any transaction (see above). A refusal is an answer, not an
     * exception, so one wrong line does not stop the file.
     *
     * @param captured the amount of the line with the currency of the file, at most the authorized amount
     */
    public Settlement settleCapture(UUID transactionId, Money captured) {
        if (!captured.isPositive()) {
            throw new IllegalArgumentException("A captured amount is always positive");
        }
        Settlement answer = ownTransaction.execute(status -> settleUnderLock(transactionId, captured));
        if (answer.isRefused()) {
            log.warn("Capture non réglée : {} (transactionId={})", answer, transactionId);
        } else {
            log.info("Capture : {} montant={} centimes (transactionId={})", answer, captured.amountMinor(),
                    transactionId);
        }
        return answer;
    }

    private Settlement settleUnderLock(UUID transactionId, Money captured) {
        Optional<Authorization> stored = authorizations.findByIdForUpdate(transactionId);
        if (stored.isEmpty()) {
            return Settlement.UNKNOWN_PAYMENT;
        }
        Authorization payment = stored.get();
        switch (payment.getStatus()) {
            case OTP_REQUIRED, REFUSEE -> {
                return Settlement.NOT_APPROVED;
            }
            case ANNULEE -> {
                return line(transactionId, LedgerEntryType.RELEASE).isPresent()
                        ? Settlement.RELEASED : Settlement.REVERSED;
            }
            case AUTORISEE -> { /* checked below */ }
        }
        if (!captured.currencyCode().equals(payment.getCurrency())) {
            return Settlement.OTHER_CURRENCY;
        }
        Optional<LedgerEntry> already = line(transactionId, LedgerEntryType.CAPTURE);
        if (already.isPresent()) {
            return already.get().getAmountCents() == captured.amountMinor()
                    ? Settlement.ALREADY_SETTLED : Settlement.OTHER_AMOUNT;
        }
        LedgerEntry debit = line(transactionId, LedgerEntryType.DEBIT)
                .orElseThrow(() -> new IllegalStateException("Approved payment without DEBIT line"));
        Money reserved = Money.ofMinor(debit.getAmountCents(), payment.getCurrency());
        if (captured.isGreaterThan(reserved)) {
            return Settlement.ABOVE_AUTHORIZED_AMOUNT;
        }

        Account account = accounts.findByIdForUpdate(payment.getAccountId()).orElseThrow();
        Instant now = clock.instant();
        account.capture(reserved, captured);
        ledger.save(LedgerEntry.capture(debit, captured, now));
        Money rest = reserved.minus(captured);
        if (rest.isPositive()) {
            recordRelease(payment, debit, rest, account, now);
        }
        return Settlement.SETTLED;
    }

    /**
     * Gives back every reservation older than cartati.issuer.hold-expiry. Called every minute by HoldReleaseJob.
     * A payment already refunded is left alone: a refund means the merchant was paid, so its capture is still to
     * come, and releasing it too would give the same money twice.
     *
     * @return how many were released
     */
    public int releaseExpired() {
        Instant limit = clock.instant().minus(properties.holdExpiry());
        int released = 0;
        for (UUID transactionId : ledger.findReservedBefore(limit)) {
            try {
                if (Boolean.TRUE.equals(ownTransaction.execute(status -> releaseUnderLock(transactionId)))) {
                    released++;
                }
            } catch (RuntimeException e) {
                // the others must not wait for this one; it is tried again at the next pass
                log.error("Réservation non libérée (transactionId={})", transactionId, e);
            }
        }
        if (released > 0) {
            log.info("Réservations expirées libérées : {}", released);
        }
        return released;
    }

    /** Reads everything again under the lock: the payment may have been captured or cancelled since the search. */
    private boolean releaseUnderLock(UUID transactionId) {
        Authorization payment = authorizations.findByIdForUpdate(transactionId).orElseThrow();
        if (payment.getStatus() != AuthorizationStatus.AUTORISEE
                || line(transactionId, LedgerEntryType.CAPTURE).isPresent()
                || ledger.sumRefunded(transactionId) > 0) {
            return false;
        }
        LedgerEntry debit = line(transactionId, LedgerEntryType.DEBIT)
                .orElseThrow(() -> new IllegalStateException("Approved payment without DEBIT line"));
        Money reserved = Money.ofMinor(debit.getAmountCents(), payment.getCurrency());

        Account account = accounts.findByIdForUpdate(payment.getAccountId()).orElseThrow();
        Instant now = clock.instant();
        payment.reverse(now);
        account.release(reserved);
        recordRelease(payment, debit, reserved, account, now);
        return true;
    }

    /** The trace of released money: ledger, limits of the card, event. The account was already changed. */
    private void recordRelease(Authorization payment, LedgerEntry debit, Money amount, Account account, Instant now) {
        LedgerEntry release = ledger.save(LedgerEntry.release(debit, amount, now));
        // the day the payment was counted, not today
        dailySpend.removeSpent(payment.getCardId(), LocalDate.ofInstant(debit.getCreatedAt(), ZoneOffset.UTC),
                amount.amountMinor());
        operations.reservationReleased(payment, release, account);
    }

    private Optional<LedgerEntry> line(UUID transactionId, LedgerEntryType type) {
        return ledger.findByOperationIdAndEntryType(transactionId, type);
    }
}
