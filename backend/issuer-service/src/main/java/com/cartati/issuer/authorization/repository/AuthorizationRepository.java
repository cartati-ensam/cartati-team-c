package com.cartati.issuer.authorization.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.Authorization;

import jakarta.persistence.LockModeType;

/**
 * Decisions, keyed by transactionId.
 * findById(transactionId) answers "did I already decide this payment?" (duplicate request).
 */
public interface AuthorizationRepository extends JpaRepository<Authorization, UUID> {

    /**
     * SELECT ... FOR UPDATE on one payment, to check its OTP (CFL-81). Two codes sent at the
     * same time for the same payment are checked one after the other, so each wrong code
     * counts. Must be called inside a transaction; the lock ends at commit.
     * Lock order, always: this authorization first, then its account.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Authorization a WHERE a.transactionId = :transactionId")
    Optional<Authorization> findByIdForUpdate(@Param("transactionId") UUID transactionId);

    /**
     * Was a payment ever approved with this card (CFL-129)? Also true once that payment is reversed, captured or
     * refunded: a single-use card stays used (contract with card-service). An approved payment always keeps its
     * authorization code, a refused one or one still waiting for its code never has one.
     */
    @Query("""
            SELECT count(a) > 0 FROM Authorization a
            WHERE a.cardId = :cardId AND a.authorizationCode IS NOT NULL
            """)
    boolean wasEverApprovedWith(@Param("cardId") UUID cardId);

    /**
     * Until the end of THIS transaction, a wait for a locked row fails after this time instead of lasting
     * for ever (CFL-89). Same as SET LOCAL lock_timeout: the connection goes back to the pool unchanged, so
     * the reconciliation module and the reversals keep their normal waits.
     *
     * @param timeout with its unit, e.g. "500ms"
     */
    @Query(value = "SELECT set_config('lock_timeout', :timeout, true)", nativeQuery = true)
    String limitLockWait(@Param("timeout") String timeout);
}
