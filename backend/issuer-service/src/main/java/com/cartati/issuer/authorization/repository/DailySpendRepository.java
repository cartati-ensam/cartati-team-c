package com.cartati.issuer.authorization.repository;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.authorization.domain.DailySpend;

/**
 * What a card spent, day by day (rule 3).
 * Daily limit: findById(new DailySpend.Key(cardId, today)).
 * Monthly limit: sumBetween(cardId, first day of the month, today).
 */
public interface DailySpendRepository extends JpaRepository<DailySpend, DailySpend.Key> {

    /** Total spent by the card between two days, both included. 0 when nothing was spent. */
    @Query("""
            SELECT COALESCE(SUM(d.amountCents), 0) FROM DailySpend d
            WHERE d.cardId = :cardId AND d.spendDate BETWEEN :from AND :to
            """)
    long sumBetween(@Param("cardId") UUID cardId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * Adds an approved amount to what the card spent that day (CFL-75): creates the row of the day,
     * or adds to it. One SQL statement, so two payments of the same card never lose an amount.
     * Called in the transaction of the reservation, under the account lock. The persistence context is
     * NOT cleared: the locked account and the authorization being decided stay managed.
     */
    @Modifying
    @Query(value = """
            INSERT INTO daily_spend (card_id, spend_date, amount_cents) VALUES (:cardId, :day, :amount)
            ON CONFLICT (card_id, spend_date)
            DO UPDATE SET amount_cents = daily_spend.amount_cents + EXCLUDED.amount_cents
            """, nativeQuery = true)
    void addSpent(@Param("cardId") UUID cardId, @Param("day") LocalDate day, @Param("amount") long amountCents);

    /**
     * Takes a reversed amount back from the day it was spent (CFL-88), so a cancelled payment does not use
     * the card's limits. Under the account lock. The database refuses a total below 0.
     */
    @Modifying
    @Query(value = """
            UPDATE daily_spend SET amount_cents = amount_cents - :amount
            WHERE card_id = :cardId AND spend_date = :day
            """, nativeQuery = true)
    void removeSpent(@Param("cardId") UUID cardId, @Param("day") LocalDate day, @Param("amount") long amountCents);
}
