package com.cartati.issuer.repository;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.issuer.domain.DailySpend;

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
}
