package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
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
import com.cartati.issuer.authorization.domain.Deposit;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.dto.AccountResponse;
import com.cartati.issuer.authorization.dto.DepositRequest;
import com.cartati.issuer.authorization.exception.AccountNotFoundException;
import com.cartati.issuer.authorization.exception.DepositConflictException;
import com.cartati.issuer.authorization.exception.DepositRefusedException;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;
import com.cartati.issuer.authorization.repository.DepositRepository;
import com.cartati.issuer.authorization.repository.LedgerEntryRepository;

/**
 * Cash deposits at the counter (CFL-156, ISS-04). The gateway keeps the call to AGENT and ADMIN.
 *
 * <pre>
 * Idempotency-Key already used?  same deposit -> the account as it is now;  another one -> 409
 * else, in ONE transaction, the account locked (a payment at the same time cannot lose this credit):
 *     unknown -> 404;  CLOSED -> 422 ACCOUNT_CLOSED
 *     PREPAID and balance + amount above the card's maxBalanceMinor -> 422 MAX_BALANCE_EXCEEDED
 *     balance + amount, one deposits row (created_by = the agent), one DEPOSIT ledger line
 * </pre>
 *
 * No card.operation.recorded: the contract only knows card operations, a deposit is on an account.
 */
@Service
public class DepositService {

    private static final Logger log = LoggerFactory.getLogger(DepositService.class);

    private final AccountRepository accounts;
    private final DepositRepository deposits;
    private final LedgerEntryRepository ledger;
    private final CardSnapshotRepository cardSnapshots;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public DepositService(AccountRepository accounts, DepositRepository deposits, LedgerEntryRepository ledger,
                          CardSnapshotRepository cardSnapshots, TransactionTemplate transaction, Clock clock) {
        this.accounts = accounts;
        this.deposits = deposits;
        this.ledger = ledger;
        this.cardSnapshots = cardSnapshots;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Credits the account once per Idempotency-Key and answers its new balance. */
    public AccountResponse deposit(UUID agentId, UUID accountId, String idempotencyKey, DepositRequest request) {
        Optional<Deposit> already = deposits.findByIdempotencyKey(idempotencyKey);
        if (already.isPresent()) {
            return replay(already.get(), accountId, request);
        }

        Money amount = Money.ofMinor(request.amountMinor(), request.currency());
        Account credited;
        try {
            credited = transaction.execute(status ->
                    credit(agentId, accountId, idempotencyKey, amount, request.label()));
        } catch (DataIntegrityViolationException e) {
            // the same key was saved at the same moment by another request: its deposit wins, this one is undone
            Deposit winner = deposits.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            return replay(winner, accountId, request);
        }
        log.info("Dépôt enregistré : accountId={} montant={} centimes par l'agent {}", accountId,
                amount.amountMinor(), agentId);
        return AccountResponse.of(credited);
    }

    /** Runs inside the transaction: the account stays locked until commit. */
    private Account credit(UUID agentId, UUID accountId, String idempotencyKey, Money amount, String label) {
        Account account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        if (account.isClosed()) {
            log.warn("Dépôt refusé : compte {} fermé", accountId);
            throw new DepositRefusedException(DepositRefusedException.Reason.ACCOUNT_CLOSED);
        }
        if (account.getAccountType() == AccountType.PREPAID) {
            Optional<Long> maxBalance = cardSnapshots.findMaxBalanceOfAccount(accountId);
            if (maxBalance.isPresent() && account.balance().plus(amount).amountMinor() > maxBalance.get()) {
                log.warn("Dépôt refusé : plafond de solde de la carte prépayée dépassé (compte {})", accountId);
                throw new DepositRefusedException(DepositRefusedException.Reason.MAX_BALANCE_EXCEEDED);
            }
        }

        Instant now = clock.instant();
        account.deposit(amount);
        // saveAndFlush: a key saved at the same moment fails HERE (UNIQUE), and the whole credit rolls back
        Deposit deposit = deposits.saveAndFlush(Deposit.record(accountId, amount, label, agentId,
                idempotencyKey, now));
        ledger.save(LedgerEntry.deposit(accountId, deposit.getId(), amount, now));
        return account;
    }

    /** A retried deposit: the account as it is now, or 409 if the key came with another deposit. */
    private AccountResponse replay(Deposit stored, UUID accountId, DepositRequest request) {
        boolean sameData = stored.getAccountId().equals(accountId)
                && stored.amount().amountMinor() == request.amountMinor()
                && stored.amount().currencyCode().equals(request.currency())
                && Objects.equals(stored.getLabel(), request.label());
        if (!sameData) {
            log.warn("Idempotency-Key déjà utilisée pour un autre dépôt : 409");
            throw new DepositConflictException();
        }
        log.info("Dépôt en double : pas de second crédit (depositId={})", stored.getId());
        Account account = accounts.findById(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        return AccountResponse.of(account);
    }
}
