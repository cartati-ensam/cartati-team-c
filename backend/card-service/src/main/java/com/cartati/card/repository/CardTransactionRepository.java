package com.cartati.card.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.cartati.card.domain.CardTransaction;
import com.cartati.card.domain.OperationType;

public interface CardTransactionRepository extends JpaRepository<CardTransaction, CardTransaction.Key> {

    /**
     * History of some cards. Every filter is always given (all types, a very wide period when there is no
     * month), so the query never compares with a NULL parameter. Uses idx_card_transactions_card.
     */
    @Query("""
            SELECT t FROM CardTransaction t
            WHERE t.cardId IN :cardIds
              AND t.type IN :types
              AND t.occurredAt >= :from AND t.occurredAt < :to
            """)
    Page<CardTransaction> history(@Param("cardIds") Collection<UUID> cardIds,
                                  @Param("types") Collection<OperationType> types,
                                  @Param("from") Instant from,
                                  @Param("to") Instant to,
                                  Pageable pageable);

    List<CardTransaction> findByOperationIdOrderByOccurredAtAsc(UUID operationId);

    /** Every line of one payment: the authorization, then its reversal or refunds. */
    List<CardTransaction> findByTransactionIdOrderByOccurredAtAsc(UUID transactionId);
}
