package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.LedgerEntryType;
import com.cartati.issuer.authorization.domain.OtpChallenge;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.AuthorizationRepository;
import com.cartati.issuer.authorization.repository.DailySpendRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;
import com.cartati.issuer.authorization.repository.OtpChallengeRepository;

/**
 * Cancels a payment (CFL-88). The switch retries until it gets a 200, so the same reversal may come many
 * times, and even before the authorization it cancels. The answer is always ANNULEE.
 *
 * <pre>
 * In ONE transaction, the authorization locked:
 *   AUTORISEE      -> ANNULEE; hold released, ledger REVERSAL, daily_spend of the payment's day reduced,
 *                     event card.operation.recorded (REVERSAL / ANNULEE)
 *                     (already captured or refunded, even in part: nothing moves, see giveBack)
 *   OTP_REQUIRED   -> ANNULEE; the code is wiped. Nothing was reserved: no ledger line, no event
 *   REFUSEE        -> nothing moves, the row stays REFUSEE
 *   ANNULEE        -> nothing moves (retry, or reservation expired: CFL-159)
 *   not received   -> a row ANNULEE without amount: the late authorization finds it and is refused
 * </pre>
 *
 * Lock order as everywhere: the authorization, then its account, and BOTH before any write. Otherwise a
 * duplicate authorization holding the account could wait for the row changed here, and block both.
 */
@Service
public class ReversalService {

    private static final Logger log = LoggerFactory.getLogger(ReversalService.class);

    private final AuthorizationRepository authorizations;
    private final AccountRepository accounts;
    private final LedgerEntryRepository ledger;
    private final DailySpendRepository dailySpend;
    private final OtpChallengeRepository otpChallenges;
    private final CardOperationPublisher operations;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public ReversalService(AuthorizationRepository authorizations, AccountRepository accounts,
                           LedgerEntryRepository ledger, DailySpendRepository dailySpend,
                           OtpChallengeRepository otpChallenges, CardOperationPublisher operations,
                           TransactionTemplate transaction, Clock clock) {
        this.authorizations = authorizations;
        this.accounts = accounts;
        this.ledger = ledger;
        this.dailySpend = dailySpend;
        this.otpChallenges = otpChallenges;
        this.operations = operations;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Idempotent on transactionId: the money is given back once, whatever the retries. */
    public AuthorizationResponse reverse(UUID transactionId) {
        Authorization reversed;
        try {
            reversed = transaction.execute(status -> reverseUnderLock(transactionId));
        } catch (DataIntegrityViolationException e) {
            // the authorization (or another reversal) was saved between our read and our insert: the row
            // exists now and is never deleted, so this second try finds it and really cancels it
            log.info("Paiement enregistré au même moment que son annulation : nouvel essai");
            reversed = transaction.execute(status -> reverseUnderLock(transactionId));
        }
        return AuthorizationResponse.reversed(reversed, clock.instant());
    }

    private Authorization reverseUnderLock(UUID transactionId) {
        Instant now = clock.instant();
        Optional<Authorization> stored = authorizations.findByIdForUpdate(transactionId);
        if (stored.isEmpty()) {
            log.info("Annulation reçue avant l'autorisation : mémorisée");
            return authorizations.saveAndFlush(Authorization.reversedBeforeAuthorization(transactionId, now));
        }

        Authorization authorization = stored.get();
        switch (authorization.getStatus()) {
            case AUTORISEE -> giveBack(authorization, now);
            case OTP_REQUIRED -> {
                authorization.reverse(now);
                otpChallenges.findByTransactionId(transactionId).ifPresent(OtpChallenge::forgetCode);
                log.info("Paiement annulé pendant l'attente de l'OTP : rien n'était réservé");
            }
            case REFUSEE, ANNULEE -> log.info("Annulation sans effet : paiement déjà {}", authorization.getStatus());
        }
        return authorization;
    }

    /**
     * Never after the capture (CFL-159): the reservation is over. Never after a refund (CFL-110): a refund means
     * the merchant was paid. A captured payment cannot be cancelled (the switch refuses it), only refunded.
     */
    private void giveBack(Authorization authorization, Instant now) {
        UUID transactionId = authorization.getTransactionId();
        if (ledger.findByOperationIdAndEntryType(transactionId, LedgerEntryType.CAPTURE).isPresent()
                || ledger.sumRefunded(transactionId) > 0) {
            log.warn("Annulation sans effet : paiement déjà encaissé ou remboursé, en tout ou en partie");
            return;
        }
        Account account = accounts.findByIdForUpdate(authorization.getAccountId()).orElseThrow();
        LedgerEntry debit = ledger.findByOperationIdAndEntryType(transactionId, LedgerEntryType.DEBIT)
                .orElseThrow(() -> new IllegalStateException("Approved payment without DEBIT line"));
        Money amount = Money.ofMinor(debit.getAmountCents(), authorization.getCurrency());

        authorization.reverse(now);
        account.release(amount);
        ledger.save(LedgerEntry.reversalOf(debit, now));
        // the day the payment was counted, not today: the reversal may come after midnight
        dailySpend.removeSpent(authorization.getCardId(),
                LocalDate.ofInstant(debit.getCreatedAt(), ZoneOffset.UTC), amount.amountMinor());
        operations.authorizationReversed(authorization);
        log.info("Paiement annulé : {} centimes libérés", amount.amountMinor());
    }
}
