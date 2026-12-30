package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.dto.AccountResponse;
import com.cartati.issuer.authorization.dto.CreateAccountRequest;
import com.cartati.issuer.authorization.exception.AccountAccessDeniedException;
import com.cartati.issuer.authorization.exception.AccountConflictException;
import com.cartati.issuer.authorization.exception.AccountNotFoundException;
import com.cartati.issuer.authorization.repository.AccountRepository;

/**
 * Accounts of the cardholders (CFL-75): opened by an agent, read by their owner.
 *
 * <pre>
 * open:  Idempotency-Key already used?  same data -> the same account;  other data -> 409
 *        else a new empty ACTIVE account, owner = ownerUserId, agent = X-User-Id of the call
 * list:  every account of one cardholder, for the client file of the agency (AGENT or ADMIN, checked by the controller)
 * find:  unknown -> 404;  not the caller's -> 403;  else balance, hold and available
 * </pre>
 *
 * Money only moves through an authorization (reservation), never through these operations.
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final AccountRepository accounts;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public AccountService(AccountRepository accounts, TransactionTemplate transaction, Clock clock) {
        this.accounts = accounts;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Opens an account. The same Idempotency-Key twice gives the same account, never a second one. */
    public AccountResponse open(UUID agentId, String idempotencyKey, CreateAccountRequest request) {
        Optional<Account> already = accounts.findByIdempotencyKey(idempotencyKey);
        if (already.isPresent()) {
            return replay(already.get(), request);
        }

        Account saved;
        try {
            saved = transaction.execute(status -> accounts.saveAndFlush(Account.open(request.ownerUserId(),
                    request.type(), request.currencyOrDefault(), agentId, idempotencyKey, clock.instant())));
        } catch (DataIntegrityViolationException e) {
            // the same key was saved at the same moment by another request: that account wins
            Account winner = accounts.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            return replay(winner, request);
        }
        log.info("Compte ouvert : accountId={} type={} par l'agent {}", saved.getId(), saved.getAccountType(), agentId);
        return AccountResponse.of(saved);
    }

    /**
     * Every account of a cardholder, oldest first; an empty list when there is none. Read-only.
     * The caller must already be known to be an AGENT or ADMIN.
     */
    public List<AccountResponse> listForOwner(UUID ownerUserId) {
        return accounts.findByOwnerUserIdOrderByCreatedAtAscIdAsc(ownerUserId).stream()
                .map(AccountResponse::of)
                .toList();
    }

    /** The balance of an account, for its owner only. Read-only. */
    public AccountResponse find(UUID accountId, UUID userId) {
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        if (!account.isOwnedBy(userId)) {
            log.warn("Lecture refusée : le compte {} n'appartient pas à l'utilisateur", accountId);
            throw new AccountAccessDeniedException();
        }
        return AccountResponse.of(account);
    }

    /** A retried opening: the stored account, or 409 if the key came with other data. */
    private static AccountResponse replay(Account stored, CreateAccountRequest request) {
        boolean sameData = stored.isOwnedBy(request.ownerUserId())
                && stored.getAccountType() == request.type()
                && Objects.equals(stored.getCurrency(), request.currencyOrDefault());
        if (!sameData) {
            log.warn("Idempotency-Key déjà utilisée avec d'autres données : 409");
            throw new AccountConflictException();
        }
        log.info("Ouverture de compte en double : compte existant renvoyé (accountId={})", stored.getId());
        return AccountResponse.of(stored);
    }
}
