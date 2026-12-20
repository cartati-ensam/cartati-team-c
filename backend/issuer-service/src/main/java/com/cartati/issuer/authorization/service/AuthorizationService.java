package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.client.CardServiceClient;
import com.cartati.issuer.authorization.config.OtpProperties;
import com.cartati.issuer.authorization.config.ResponseTimeProperties;
import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.CardSnapshot;
import com.cartati.issuer.authorization.domain.DailySpend;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.OtpChallenge;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.dto.CardVerificationRequest;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.AuthorizationConflictException;
import com.cartati.issuer.authorization.exception.AuthorizationNotFoundException;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;
import com.cartati.issuer.authorization.messaging.CardOperationPublisher;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.AuthorizationRepository;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;
import com.cartati.issuer.authorization.repository.DailySpendRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;
import com.cartati.issuer.authorization.repository.OtpChallengeRepository;

/**
 * The issuer's decision for one payment (CFL-74, CFL-81, contracts/switch-issuer.yaml).
 *
 * <pre>
 * 1. Already decided (same transactionId)?  same data -> stored answer;  other data -> 409
 *      stored OTP_REQUIRED + otp sent        -> check the code (step 4 below)
 * 2. Live card check (card-service)           failure -> BANQUE_INDISPONIBLE; result != OK -> its refusal code
 * 3. ECOMMERCE: save OTP_REQUIRED + the HASH of a new code, answer OTP_REQUIRED (nothing debited)
 *    TERMINAL / WALLET_QR: decide now (5)
 * 4. Same transactionId + otp: card checked again, then ONE transaction:
 *      lock the authorization (SELECT ... FOR UPDATE)
 *      expired code                           -> OTP_INVALIDE
 *      wrong code                             -> one attempt used; OTP_REQUIRED, or OTP_INVALIDE after the last one
 *      right code                             -> decide (5)
 * 5. Decision, in ONE short transaction:
 *      lock the account (SELECT ... FOR UPDATE)
 *      account closed                         -> CARTE_BLOQUEE (CFL-123)
 *      single-use virtual card that already paid  -> CARTE_EXPIREE (CFL-129)
 *      payment in another currency than the account -> SOLDE_INSUFFISANT
 *      daily / monthly limits                 -> PLAFOND_DEPASSE
 *      available money (balance - hold)       -> SOLDE_INSUFFISANT
 *      CFL-75, same lock: reserve the amount (hold), ledger DEBIT line, daily_spend
 *      AUTORISEE + authorization code
 * 6. CFL-158, in the transaction of every FINAL decision (AUTORISEE / REFUSEE) on a known card:
 *      card.operation.recorded written to outbox_events, sent to card-service later by OutboxRelay
 * 7. CFL-89, answer in under 2 s: a row locked by another payment for too long (lock-timeout, 500 ms)
 *      -> everything rolled back, nothing reserved, refused BANQUE_INDISPONIBLE
 * </pre>
 *
 * Every decision, approval or refusal, is saved: a duplicate request gets the same answer.
 * The card-service call is made BEFORE any transaction, so nothing is locked while waiting
 * for the network. A payment is never accepted when something is unknown.
 *
 * <p>CFL-129, a virtual card that expires during an authorization: its LAST card check decides. Valid at that
 * check, the payment goes on even if the card expires a moment later; the stored decision is answered again to
 * a retry of the same transactionId, without a new check. A new transactionId is checked again: CARTE_EXPIREE.
 * An online payment is checked again with its code (step 4): a card expired while the code was typed is refused.
 *
 * <p>CFL-129, a single-use virtual card: card-service marks it used only when it reads the event of the approval,
 * so two payments at the same moment are both "OK" there. The account lock puts them in a row, and the second one
 * sees the first approval: CARTE_EXPIREE. A refused payment does not use the card.
 * The one-time code is never logged nor stored in clear: its hash checks it, and an encrypted copy lets its
 * owner read it in the app until the payment is decided (CFL-84, PendingOtpService).
 */
@Service
public class AuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationService.class);

    private final AuthorizationRepository authorizations;
    private final AccountRepository accounts;
    private final CardSnapshotRepository cardSnapshots;
    private final DailySpendRepository dailySpend;
    private final LedgerEntryRepository ledger;
    private final OtpChallengeRepository otpChallenges;
    private final CardOperationPublisher operations;
    private final CardServiceClient cardService;
    private final AuthorizationCodeGenerator codeGenerator;
    private final OtpService otp;
    private final OtpProperties otpProperties;
    private final String lockTimeout;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public AuthorizationService(AuthorizationRepository authorizations, AccountRepository accounts,
                                CardSnapshotRepository cardSnapshots, DailySpendRepository dailySpend,
                                LedgerEntryRepository ledger, OtpChallengeRepository otpChallenges,
                                CardOperationPublisher operations, CardServiceClient cardService,
                                AuthorizationCodeGenerator codeGenerator, OtpService otp,
                                OtpProperties otpProperties, ResponseTimeProperties responseTime,
                                TransactionTemplate transaction, Clock clock) {
        this.authorizations = authorizations;
        this.accounts = accounts;
        this.cardSnapshots = cardSnapshots;
        this.dailySpend = dailySpend;
        this.ledger = ledger;
        this.otpChallenges = otpChallenges;
        this.operations = operations;
        this.cardService = cardService;
        this.codeGenerator = codeGenerator;
        this.otp = otp;
        this.otpProperties = otpProperties;
        this.lockTimeout = responseTime.lockTimeout().toMillis() + "ms";
        this.transaction = transaction;
        this.clock = clock;
    }

    public AuthorizationResponse authorize(AuthorizationRequest request) {
        // 1. known transactionId: answer what was already decided, or check the OTP it waits for
        Optional<Authorization> stored = authorizations.findById(request.transactionId());
        if (stored.isPresent()) {
            if (isOtpAnswer(stored.get(), request)) {
                return checkOtp(request);
            }
            return replay(stored.get(), request);
        }

        // 2. live card check (rules 1 and 2), outside any transaction
        CardVerificationResponse card;
        try {
            card = cardService.verify(CardVerificationRequest.from(request));
        } catch (CardServiceUnavailableException e) {
            return save(request, null, () -> refused(request, null, RefusalCode.BANQUE_INDISPONIBLE));
        }
        Optional<RefusalCode> cardRefusal = CardCheckMapper.refusalFor(card.result());
        if (cardRefusal.isPresent()) {
            return save(request, card, () -> refused(request, card, cardRefusal.get()));
        }

        // 3. online payment: ask for the one-time code first (simplified 3-D Secure)
        if (request.channel() == AuthorizationRequest.Channel.ECOMMERCE) {
            return askForOtp(request, card);
        }

        // 5. limits and balance (rules 3 and 4), under the account lock
        return save(request, card, () -> newAuthorization(request, card, decideUnderLock(request, card)));
    }

    /**
     * GET /api/issuer/authorizations/{transactionId}: what was decided, used by the switch after a timeout.
     * Read-only: never decides, never moves money.
     */
    public AuthorizationResponse find(UUID transactionId) {
        return authorizations.findById(transactionId)
                .map(stored -> AuthorizationResponse.of(stored, clock.instant()))
                .orElseThrow(() -> new AuthorizationNotFoundException(transactionId));
    }

    // ── OTP (CFL-81) ────────────────────────────────────────────────────────

    /** The resubmission that finishes the challenge: same payment, same data, with the code. */
    private static boolean isOtpAnswer(Authorization stored, AuthorizationRequest request) {
        return stored.getStatus() == AuthorizationStatus.OTP_REQUIRED
                && request.otp() != null
                && sameBusinessData(stored, request);
    }

    /**
     * Step 3: saves OTP_REQUIRED and the hash of a new code in ONE transaction (the challenge
     * needs its authorization: foreign key). The code itself is never logged nor stored in clear.
     */
    private AuthorizationResponse askForOtp(AuthorizationRequest request, CardVerificationResponse card) {
        String code = otp.generate();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(otpProperties.ttl());
        String codeHash = otp.hash(request.transactionId(), code);
        // CFL-84: kept encrypted, so its owner reads it in the app (GET /api/issuer/otp/pending)
        String codeEncrypted = otp.encrypt(request.transactionId(), code);

        return persist(request, card, () -> {
            Authorization saved = authorizations.saveAndFlush(Authorization.otpRequired(request.transactionId(),
                    card.cardId(), request.amountMinor(), request.currency(), request.merchantId(),
                    card.maskedPan(), now));
            otpChallenges.saveAndFlush(OtpChallenge.create(request.transactionId(), codeHash, codeEncrypted,
                    expiresAt, now));
            log.info("OTP demandé, valable jusqu'à {}", expiresAt);
            return saved;
        });
    }

    /** Step 4: the card is checked again (it may have been blocked since), then the code under lock. */
    private AuthorizationResponse checkOtp(AuthorizationRequest request) {
        CardVerificationResponse card;
        RefusalCode cardRefusal;
        try {
            card = cardService.verify(CardVerificationRequest.from(request));
            cardRefusal = CardCheckMapper.refusalFor(card.result()).orElse(null);
        } catch (CardServiceUnavailableException e) {
            card = null;
            cardRefusal = RefusalCode.BANQUE_INDISPONIBLE;
        }
        CardVerificationResponse checkedCard = card;
        RefusalCode refusal = cardRefusal;

        Authorization decided;
        try {
            decided = inTransaction(() -> checkOtpUnderLock(request, checkedCard, refusal));
        } catch (PessimisticLockingFailureException e) {
            log.warn("Compte occupé par un autre paiement pendant plus de {} : refus", lockTimeout);
            decided = inTransaction(() -> refuseWaitingForOtp(request.transactionId()));
        }
        log.info("Décision : status={} refusalCode={}", decided.getStatus(), decided.getRefusalCode());
        return AuthorizationResponse.of(decided, clock.instant());
    }

    /** Runs inside the transaction: the authorization stays locked until commit. */
    private Authorization checkOtpUnderLock(AuthorizationRequest request, CardVerificationResponse card,
                                            RefusalCode cardRefusal) {
        Authorization authorization = authorizations.findByIdForUpdate(request.transactionId()).orElseThrow();
        Instant now = clock.instant();

        // another request finished this payment while we were waiting for the lock: its answer stands
        // (and its event was written by that request: none here)
        if (authorization.getStatus() != AuthorizationStatus.OTP_REQUIRED) {
            log.info("OTP reçu pour un paiement déjà décidé : réponse enregistrée renvoyée");
            return authorization;
        }
        decideWithOtp(authorization, request, card, cardRefusal, now);
        if (authorization.getStatus() != AuthorizationStatus.OTP_REQUIRED) {
            // CFL-84: decided, the code is of no use any more: nobody can read it again in the app
            otpChallenges.findByTransactionId(request.transactionId()).ifPresent(OtpChallenge::forgetCode);
        }
        // CFL-158: same transaction. Nothing is written while the payment still waits for a code.
        operations.authorizationDecided(authorization);
        return authorization;
    }

    /** The account stayed locked (CFL-89): the payment waiting for its code is refused, nothing was reserved. */
    private Authorization refuseWaitingForOtp(UUID transactionId) {
        Authorization authorization = authorizations.findByIdForUpdate(transactionId).orElseThrow();
        if (authorization.getStatus() != AuthorizationStatus.OTP_REQUIRED) {
            return authorization;   // decided meanwhile by another request: its answer stands
        }
        authorization.refuse(null, RefusalCode.BANQUE_INDISPONIBLE, clock.instant());
        otpChallenges.findByTransactionId(transactionId).ifPresent(OtpChallenge::forgetCode);
        operations.refusedAccountBusy(authorization);
        return authorization;
    }

    /** The answer to a code: changes the authorization, or leaves it OTP_REQUIRED while attempts are left. */
    private void decideWithOtp(Authorization authorization, AuthorizationRequest request,
                               CardVerificationResponse card, RefusalCode cardRefusal, Instant now) {
        if (cardRefusal != null) {
            authorization.refuse(null, cardRefusal, now);
            return;
        }
        // the code must come with the card of the first request, not another one
        if (!Objects.equals(card.cardId(), authorization.getCardId())) {
            log.warn("OTP envoyé avec une autre carte que la demande initiale : 409");
            throw new AuthorizationConflictException(request.transactionId());
        }

        Optional<OtpChallenge> found = otpChallenges.findByTransactionId(request.transactionId());
        if (found.isEmpty()) {
            log.warn("Aucun OTP enregistré pour ce paiement : refus");
            authorization.refuse(null, RefusalCode.OTP_INVALIDE, now);
            return;
        }
        OtpChallenge challenge = found.get();

        if (challenge.isExpired(now)) {
            log.info("OTP expiré : refus");
            authorization.refuse(null, RefusalCode.OTP_INVALIDE, now);
            return;
        }
        if (!otp.matches(challenge, request.otp())) {
            challenge.recordFailedAttempt();
            int left = challenge.attemptsLeft(otpProperties.maxAttempts());
            log.warn("OTP faux : essais restants={}", left);
            if (left == 0) {
                authorization.refuse(null, RefusalCode.OTP_INVALIDE, now);
            }
            return;   // still OTP_REQUIRED while attempts are left
        }

        log.info("OTP correct : contrôle des plafonds et du solde");
        Decision decision = decideUnderLock(request, card);
        if (decision.approved()) {
            authorization.approve(decision.accountId(), decision.authorizationCode(), now);
        } else {
            authorization.refuse(decision.accountId(), decision.refusalCode(), now);
        }
    }

    // ── decision (rules 3 and 4) ────────────────────────────────────────────

    /**
     * Rules 3 and 4, then the reservation (CFL-75). Runs inside a transaction: the account stays locked
     * until commit, so two payments never spend the same money. Returns only the decision, applied either
     * to a new authorization (TERMINAL, WALLET_QR) or to the one waiting for its OTP: limits, balance
     * and the reservation live in ONE place.
     */
    private Decision decideUnderLock(AuthorizationRequest request, CardVerificationResponse card) {
        long amount = request.amountMinor();

        Optional<Account> account = card.accountId() == null
                ? Optional.empty()
                : accounts.findByIdForUpdate(card.accountId());
        if (account.isEmpty()) {
            log.warn("Compte introuvable pour cardId={} : refus", card.cardId());
            // saved WITHOUT the account id: authorizations.account_id must point to an existing account
            return Decision.refused(null, RefusalCode.BANQUE_INDISPONIBLE);
        }

        // CFL-123: a closed prepaid account pays nothing, even if card-service has not closed the card yet
        if (account.get().isClosed()) {
            log.info("Compte fermé : refus (cardId={})", card.cardId());
            return Decision.refused(card.accountId(), RefusalCode.CARTE_BLOQUEE);
        }

        // CFL-129: under the account lock, so of two payments at the same moment only the first one pays.
        // The payment waiting for its code has no authorization code yet: it never counts against itself.
        if (card.isSingleUse() && authorizations.wasEverApprovedWith(card.cardId())) {
            log.info("Carte virtuelle à usage unique déjà utilisée (cardId={}) : refus", card.cardId());
            return Decision.refused(card.accountId(), RefusalCode.CARTE_EXPIREE);
        }

        // an account only pays in its own currency: it holds nothing in another one
        if (!account.get().holds(request.currency())) {
            log.warn("Devise du paiement différente de celle du compte : refus");
            return Decision.refused(card.accountId(), RefusalCode.SOLDE_INSUFFISANT);
        }
        Money payment = Money.ofMinor(amount, request.currency());

        // limits unknown (card.status.changed not received yet): refuse, never pay without a limit
        Optional<CardSnapshot> limits = cardSnapshots.findById(card.cardId());
        if (limits.isEmpty()) {
            log.warn("Plafonds inconnus pour cardId={} : refus", card.cardId());
            return Decision.refused(card.accountId(), RefusalCode.BANQUE_INDISPONIBLE);
        }

        // rule 3: daily and monthly limits (UTC days)
        Instant now = clock.instant();   // one instant: the reversal finds the day of daily_spend from the DEBIT line
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        long spentToday = dailySpend.findById(new DailySpend.Key(card.cardId(), today))
                .map(DailySpend::getAmountCents)
                .orElse(0L);
        long spentThisMonth = dailySpend.sumBetween(card.cardId(), today.withDayOfMonth(1), today);
        if (spentToday + amount > limits.get().getDailyLimitCents()
                || spentThisMonth + amount > limits.get().getMonthlyLimitCents()) {
            return Decision.refused(card.accountId(), RefusalCode.PLAFOND_DEPASSE);
        }

        // rule 4: enough AVAILABLE money (balance minus what other payments already reserved)
        if (!account.get().canPay(payment)) {
            return Decision.refused(card.accountId(), RefusalCode.SOLDE_INSUFFISANT);
        }

        // CFL-75: approved. Everything below is in this transaction, under this lock: all or nothing.
        // The money is RESERVED (hold), the balance moves at the capture (other ticket).
        // A duplicate that got this far fails on UNIQUE (operation_id, entry_type) and rolls back.
        account.get().reserve(payment);
        ledger.save(LedgerEntry.debit(card.accountId(), request.transactionId(), payment, now));
        dailySpend.addSpent(card.cardId(), today, amount);
        log.info("Montant réservé sur le compte : {} centimes", amount);
        return Decision.approved(card.accountId(), codeGenerator.next());
    }

    /** The outcome of rules 3 and 4: approved with a code, or refused with a reason. */
    private record Decision(boolean approved, UUID accountId, RefusalCode refusalCode, String authorizationCode) {

        static Decision approved(UUID accountId, String authorizationCode) {
            return new Decision(true, accountId, null, authorizationCode);
        }

        static Decision refused(UUID accountId, RefusalCode refusalCode) {
            return new Decision(false, accountId, refusalCode, null);
        }
    }

    /** A payment decided at once (no OTP): a new row with the decision. */
    private Authorization newAuthorization(AuthorizationRequest request, CardVerificationResponse card,
                                           Decision decision) {
        if (decision.approved()) {
            return Authorization.approved(request.transactionId(), decision.accountId(), card.cardId(),
                    request.amountMinor(), request.currency(), request.merchantId(), card.maskedPan(),
                    decision.authorizationCode(), clock.instant());
        }
        return Authorization.refused(request.transactionId(), decision.accountId(), card.cardId(),
                request.amountMinor(), request.currency(), request.merchantId(), card.maskedPan(),
                decision.refusalCode(), clock.instant());
    }

    // ── saving and duplicates ───────────────────────────────────────────────

    /** Saves one new decision in its own transaction and answers it. */
    private AuthorizationResponse save(AuthorizationRequest request, CardVerificationResponse card,
                                       Supplier<Authorization> decision) {
        return persist(request, card, () -> authorizations.saveAndFlush(decision.get()));
    }

    /** One transaction in which no wait for a locked row lasts longer than lock-timeout (CFL-89). */
    private Authorization inTransaction(Supplier<Authorization> work) {
        return transaction.execute(status -> {
            authorizations.limitLockWait(lockTimeout);
            return work.get();
        });
    }

    /**
     * Runs the work in one transaction and answers the saved authorization. If the same transactionId
     * was saved at the same moment by another request (primary key violation), that stored decision wins:
     * this transaction rolls back, with its event (CFL-158), so a duplicate never sends a second one.
     *
     * A row locked for too long (CFL-89) rolls everything back too, then a refusal is saved. It names no
     * account: authorizations.account_id is a foreign key, and checking it waits for that same lock.
     */
    private AuthorizationResponse persist(AuthorizationRequest request, CardVerificationResponse card,
                                          Supplier<Authorization> work) {
        try {
            return persistOnce(request, () -> {
                Authorization decided = work.get();
                operations.authorizationDecided(decided);   // nothing for OTP_REQUIRED or an unknown card
                return decided;
            });
        } catch (PessimisticLockingFailureException e) {
            log.warn("Compte occupé par un autre paiement pendant plus de {} : refus", lockTimeout);
            return persistOnce(request, () -> {
                Authorization refused = authorizations.saveAndFlush(Authorization.refused(request.transactionId(),
                        null, card == null ? null : card.cardId(), request.amountMinor(), request.currency(),
                        request.merchantId(), card == null ? null : card.maskedPan(),
                        RefusalCode.BANQUE_INDISPONIBLE, clock.instant()));
                operations.refusedAccountBusy(refused);
                return refused;
            });
        }
    }

    private AuthorizationResponse persistOnce(AuthorizationRequest request, Supplier<Authorization> work) {
        Authorization saved;
        try {
            saved = inTransaction(work);
        } catch (DataIntegrityViolationException e) {
            Authorization winner = authorizations.findById(request.transactionId()).orElseThrow(() -> e);
            return replay(winner, request);
        }
        log.info("Décision : status={} refusalCode={}", saved.getStatus(), saved.getRefusalCode());
        return AuthorizationResponse.of(saved, clock.instant());
    }

    /** A known transactionId: the stored answer, or 409 if the business data differ. */
    private AuthorizationResponse replay(Authorization stored, AuthorizationRequest request) {
        // a reversal arrived first (CFL-88): this late authorization is refused. The stored row stays ANNULEE.
        if (stored.isReversedBeforeAuthorization()) {
            log.info("Autorisation reçue après son annulation : refus, rien n'est réservé");
            return AuthorizationResponse.refusedAfterReversal(request.transactionId(), clock.instant());
        }
        if (!sameBusinessData(stored, request)) {
            log.warn("transactionId déjà utilisé avec d'autres données : 409");
            throw new AuthorizationConflictException(request.transactionId());
        }
        log.info("Demande en double : réponse enregistrée renvoyée (status={})", stored.getStatus());
        return AuthorizationResponse.of(stored, clock.instant());
    }

    private static boolean sameBusinessData(Authorization stored, AuthorizationRequest request) {
        return Objects.equals(stored.getAmountCents(), request.amountMinor())
                && Objects.equals(stored.getCurrency(), request.currency())
                && Objects.equals(stored.getMerchantId(), request.merchantId());
    }

    /**
     * A refusal; card is null when card-service could not answer. The account is kept only if it exists
     * here: authorizations.account_id is a foreign key, and card-service may name an account this bank
     * does not have (the refusal would then fail with a 500).
     */
    private Authorization refused(AuthorizationRequest request, CardVerificationResponse card, RefusalCode code) {
        UUID accountId = card == null || card.accountId() == null || !accounts.existsById(card.accountId())
                ? null
                : card.accountId();
        UUID cardId = card == null ? null : card.cardId();
        String maskedPan = card == null ? null : card.maskedPan();
        return Authorization.refused(request.transactionId(), accountId, cardId, request.amountMinor(),
                request.currency(), request.merchantId(), maskedPan, code, clock.instant());
    }
}
