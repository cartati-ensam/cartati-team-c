package com.cartati.issuer.authorization.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.OtpChallenge;

/**
 * One-time codes of online payments (CFL-81, CFL-84).
 * findByTransactionId answers "which code was asked for this payment?" when the
 * acquirer sends the same transactionId again with the otp.
 */
public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, UUID> {

    Optional<OtpChallenge> findByTransactionId(UUID transactionId);

    /**
     * The codes this user may read now, newest first (CFL-84). The owner is found without calling
     * card-service: payment → its card (card_snapshots, filled by card.status.changed) → its account →
     * accounts.owner_user_id. Only a payment still waiting (OTP_REQUIRED), with a code not expired and not
     * wiped yet.
     */
    @Query("""
            SELECT new com.cartati.issuer.authorization.repository.PendingOtpRow(
                       a.transactionId, c.codeEncrypted, a.amountCents, a.currency, a.merchantId, a.panMasked,
                       c.expiresAt)
            FROM OtpChallenge c
            JOIN Authorization a ON a.transactionId = c.transactionId
            JOIN CardSnapshot s ON s.cardId = a.cardId
            JOIN Account acc ON acc.id = s.accountId
            WHERE acc.ownerUserId = :userId
              AND a.status = :waiting
              AND c.codeEncrypted IS NOT NULL
              AND c.expiresAt > :now
            ORDER BY c.createdAt DESC
            """)
    List<PendingOtpRow> findPending(@Param("userId") UUID userId, @Param("now") Instant now,
                                    @Param("waiting") AuthorizationStatus waiting, Limit limit);

    /** Wipes the encrypted codes that expired without being used (OtpCodeCleanup). Returns how many. */
    @Modifying
    @Query("UPDATE OtpChallenge c SET c.codeEncrypted = NULL WHERE c.codeEncrypted IS NOT NULL AND c.expiresAt <= :now")
    int forgetExpiredCodes(@Param("now") Instant now);
}
