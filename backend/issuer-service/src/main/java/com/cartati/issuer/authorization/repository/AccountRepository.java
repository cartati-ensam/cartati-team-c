package com.cartati.issuer.authorization.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.Account;

import jakarta.persistence.LockModeType;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    /**
     * Reads the account and LOCKS its row (SELECT ... FOR UPDATE) until the end of the transaction.
     * Two payments on the same account at the same time: the second one waits for the first,
     * then reads the balance AFTER the first debit. So the same money is never spent twice.
     * Must be called inside a transaction (TransactionTemplate): without one, the call fails (CFL-78).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") UUID id);

    /** The account opened with this Idempotency-Key, if any: a retried opening gets the same account. */
    Optional<Account> findByIdempotencyKey(String idempotencyKey);

    /** Every account of a cardholder, closed ones included, oldest first (index idx_accounts_owner). */
    List<Account> findByOwnerUserIdOrderByCreatedAtAscIdAsc(UUID ownerUserId);
}
