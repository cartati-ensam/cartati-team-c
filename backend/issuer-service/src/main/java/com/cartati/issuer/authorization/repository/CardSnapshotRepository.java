package com.cartati.issuer.authorization.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.CardSnapshot;

/** The limits of a card, keyed by cardId (rule 3). Written only from card.status.changed (CFL-157). */
public interface CardSnapshotRepository extends JpaRepository<CardSnapshot, UUID> {

    /**
     * The smallest maxBalanceMinor of the cards on this account (PREPAID only; CFL-156). Empty when no card
     * of the account has one (a current account, or a card whose card.status.changed has not arrived yet).
     */
    @Query("SELECT MIN(c.maxBalanceCents) FROM CardSnapshot c WHERE c.accountId = :accountId")
    Optional<Long> findMaxBalanceOfAccount(@Param("accountId") UUID accountId);

    /**
     * Creates the snapshot of a card, or replaces it ONLY if {@code sequence} is newer than the stored one.
     * One SQL statement: two messages of the same card at the same time cannot both win.
     *
     * @return 1 when written, 0 when a same or newer sequence is already stored (the message is outdated)
     */
    @Modifying
    @Query(value = """
            INSERT INTO card_snapshots (card_id, account_id, daily_limit_cents, monthly_limit_cents,
                                        max_balance_cents, sequence, created_at, updated_at)
            VALUES (:cardId, :accountId, :daily, :monthly, :maxBalance, :sequence, :now, :now)
            ON CONFLICT (card_id) DO UPDATE SET
                account_id          = EXCLUDED.account_id,
                daily_limit_cents   = EXCLUDED.daily_limit_cents,
                monthly_limit_cents = EXCLUDED.monthly_limit_cents,
                max_balance_cents   = EXCLUDED.max_balance_cents,
                sequence            = EXCLUDED.sequence,
                updated_at          = EXCLUDED.updated_at
            WHERE card_snapshots.sequence < EXCLUDED.sequence
            """, nativeQuery = true)
    int upsertIfNewer(@Param("cardId") UUID cardId, @Param("accountId") UUID accountId,
                      @Param("daily") long dailyLimitCents, @Param("monthly") long monthlyLimitCents,
                      @Param("maxBalance") Long maxBalanceCents, @Param("sequence") long sequence,
                      @Param("now") Instant now);
}
