package com.cartati.issuer.authorization.domain;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * What a card spent on one UTC day. Used by rule 3:
 * daily limit = this row; monthly limit = sum of the rows of the month.
 *
 * CFL-74 only reads it. Adding the amount after a debit is CFL-75 (same transaction as the debit).
 */
@Entity
@Table(name = "daily_spend")
@IdClass(DailySpend.Key.class)
public class DailySpend {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Id
    @Column(name = "spend_date")
    private LocalDate spendDate;     // UTC day

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DailySpend() {
        // for JPA
    }

    public UUID getCardId() {
        return cardId;
    }

    public LocalDate getSpendDate() {
        return spendDate;
    }

    public long getAmountCents() {
        return amountCents;
    }

    /** The primary key of daily_spend: two columns (card_id, spend_date). */
    public static class Key implements Serializable {

        private UUID cardId;
        private LocalDate spendDate;

        protected Key() {
            // for JPA
        }

        public Key(UUID cardId, LocalDate spendDate) {
            this.cardId = cardId;
            this.spendDate = spendDate;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(cardId, other.cardId)
                    && Objects.equals(spendDate, other.spendDate);
        }

        @Override
        public int hashCode() {
            return Objects.hash(cardId, spendDate);
        }
    }
}
