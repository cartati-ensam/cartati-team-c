package com.cartati.issuer.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.issuer.client.CardServiceClient;
import com.cartati.issuer.domain.Account;
import com.cartati.issuer.domain.Authorization;
import com.cartati.issuer.domain.AuthorizationStatus;
import com.cartati.issuer.domain.CardSnapshot;
import com.cartati.issuer.domain.DailySpend;
import com.cartati.issuer.domain.RefusalCode;
import com.cartati.issuer.dto.AuthorizationRequest;
import com.cartati.issuer.dto.AuthorizationResponse;
import com.cartati.issuer.dto.CardVerificationRequest;
import com.cartati.issuer.dto.CardVerificationResponse;
import com.cartati.issuer.exception.AuthorizationConflictException;
import com.cartati.issuer.exception.AuthorizationNotFoundException;
import com.cartati.issuer.exception.CardServiceUnavailableException;
import com.cartati.issuer.repository.AccountRepository;
import com.cartati.issuer.repository.AuthorizationRepository;
import com.cartati.issuer.repository.CardSnapshotRepository;
import com.cartati.issuer.repository.DailySpendRepository;

/**
 * The issuer's decision for one payment (CFL-74, contracts/switch-issuer.yaml).
 *
 * <pre>
 * 1. Already decided (same transactionId)?  same data -> stored answer;  other data -> 409
 * 2. Live card check (card-service)           failure -> BANQUE_INDISPONIBLE; result != OK -> its refusal code
 * 3. ONE short transaction:
 *      lock the account (SELECT ... FOR UPDATE)
 *      daily / monthly limits                 -> PLAFOND_DEPASSE
 *      balance                                -> SOLDE_INSUFFISANT
 *      [CFL-75: debit + ledger_entries + daily_spend, here, under the same lock]
 *      save AUTORISEE + authorization code
 * </pre>
 *
 * Every decision, approval or refusal, is saved: a duplicate request gets the same answer.
 * The card-service call is made BEFORE the transaction, so the account is never locked
 * while waiting for the network. A payment is never accepted when something is unknown.
 */
@Service
public class AuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationService.class);

    private final AuthorizationRepository authorizations;
    private final AccountRepository accounts;
    private final CardSnapshotRepository cardSnapshots;
    private final DailySpendRepository dailySpend;
    private final CardServiceClient cardService;
    private final AuthorizationCodeGenerator codeGenerator;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public AuthorizationService(AuthorizationRepository authorizations, AccountRepository accounts,
                                CardSnapshotRepository cardSnapshots, DailySpendRepository dailySpend,
                                CardServiceClient cardService, AuthorizationCodeGenerator codeGenerator,
                                TransactionTemplate transaction, Clock clock) {
        this.authorizations = authorizations;
        this.accounts = accounts;
        this.cardSnapshots = cardSnapshots;
        this.dailySpend = dailySpend;
        this.cardService = cardService;
        this.codeGenerator = codeGenerator;
        this.transaction = transaction;
        this.clock = clock;
    }

    public AuthorizationResponse authorize(AuthorizationRequest request) {
        // 1. duplicate request: answer what was already decided, never decide twice
        Optional<Authorization> stored = authorizations.findById(request.transactionId());
        if (stored.isPresent()) {
            return replay(stored.get(), request);
        }

        // 2. live card check (rules 1 and 2), outside any transaction
        CardVerificationResponse card;
        try {
            card = cardService.verify(CardVerificationRequest.from(request));
        } catch (CardServiceUnavailableException e) {
            return save(request, () -> refused(request, null, RefusalCode.BANQUE_INDISPONIBLE));
        }
        Optional<RefusalCode> cardRefusal = CardCheckMapper.refusalFor(card.result());
        if (cardRefusal.isPresent()) {
            return save(request, () -> refused(request, card, cardRefusal.get()));
        }

        // 3. limits and balance (rules 3 and 4), under the account lock
        return save(request, () -> decideUnderLock(request, card));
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

    /** Rules 3 and 4. Runs inside the transaction opened by save(): the account stays locked until commit. */
    private Authorization decideUnderLock(AuthorizationRequest request, CardVerificationResponse card) {
        long amount = request.amountMinor();

        Optional<Account> account = card.accountId() == null
                ? Optional.empty()
                : accounts.findByIdForUpdate(card.accountId());
        if (account.isEmpty()) {
            log.warn("Compte introuvable pour cardId={} : refus", card.cardId());
            // saved WITHOUT the account id: authorizations.account_id must point to an existing account
            return Authorization.refused(request.transactionId(), null, card.cardId(), amount,
                    request.currency(), request.merchantId(), card.maskedPan(),
                    RefusalCode.BANQUE_INDISPONIBLE, clock.instant());
        }

        // limits unknown (card.status.changed not received yet): refuse, never pay without a limit
        Optional<CardSnapshot> limits = cardSnapshots.findById(card.cardId());
        if (limits.isEmpty()) {
            log.warn("Plafonds inconnus pour cardId={} : refus", card.cardId());
            return refused(request, card, RefusalCode.BANQUE_INDISPONIBLE);
        }

        // rule 3: daily and monthly limits (UTC days)
        LocalDate today = LocalDate.now(clock);
        long spentToday = dailySpend.findById(new DailySpend.Key(card.cardId(), today))
                .map(DailySpend::getAmountCents)
                .orElse(0L);
        long spentThisMonth = dailySpend.sumBetween(card.cardId(), today.withDayOfMonth(1), today);
        if (spentToday + amount > limits.get().getDailyLimitCents()
                || spentThisMonth + amount > limits.get().getMonthlyLimitCents()) {
            return refused(request, card, RefusalCode.PLAFOND_DEPASSE);
        }

        // rule 4: enough money
        if (!account.get().canPay(amount)) {
            return refused(request, card, RefusalCode.SOLDE_INSUFFISANT);
        }

        // TODO CFL-75: debit the account, write the DEBIT ledger entry and add the amount to daily_spend
        // HERE, in this same transaction and under this same lock. Until then an approval moves no money:
        // do not deploy CFL-74 alone as a complete payment.
        return Authorization.approved(request.transactionId(), card.accountId(), card.cardId(), amount,
                request.currency(), request.merchantId(), card.maskedPan(), codeGenerator.next(), clock.instant());
    }

    /**
     * Saves the decision in one transaction and answers it. If the same transactionId was saved
     * at the same moment by another request (primary key violation), that stored decision wins.
     */
    private AuthorizationResponse save(AuthorizationRequest request, Supplier<Authorization> decision) {
        Authorization saved;
        try {
            saved = transaction.execute(status -> authorizations.saveAndFlush(decision.get()));
        } catch (DataIntegrityViolationException e) {
            Authorization winner = authorizations.findById(request.transactionId()).orElseThrow(() -> e);
            return replay(winner, request);
        }
        log.info("Décision : status={} refusalCode={}", saved.getStatus(), saved.getRefusalCode());
        return AuthorizationResponse.of(saved, clock.instant());
    }

    /** A known transactionId: the stored answer, or 409 if the business data differ. */
    private AuthorizationResponse replay(Authorization stored, AuthorizationRequest request) {
        // a reversal arrived first: this late authorization is never accepted
        if (stored.getStatus() == AuthorizationStatus.ANNULEE) {
            log.info("Autorisation reçue après son annulation : réponse ANNULEE");
            return AuthorizationResponse.of(stored, clock.instant());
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

    /** A refusal; card is null when card-service could not answer. */
    private Authorization refused(AuthorizationRequest request, CardVerificationResponse card, RefusalCode code) {
        UUID accountId = card == null ? null : card.accountId();
        UUID cardId = card == null ? null : card.cardId();
        String maskedPan = card == null ? null : card.maskedPan();
        return Authorization.refused(request.transactionId(), accountId, cardId, request.amountMinor(),
                request.currency(), request.merchantId(), maskedPan, code, clock.instant());
    }
}
