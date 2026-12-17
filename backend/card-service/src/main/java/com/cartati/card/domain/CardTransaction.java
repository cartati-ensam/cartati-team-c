package com.cartati.card.domain;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/**
 * One line of the card history, copied from the event card.operation.recorded (CFL-77).
 * Keyed by (operation_id, type): operation_id = transactionId for AUTHORIZATION and REVERSAL, refund_id for
 * a REFUND, topups.id for a TOPUP. Read-only here: CardOperationService inserts the rows with
 * "ON CONFLICT DO NOTHING", so a replayed event never creates a second line.
 */
@Entity
@Immutable
@Table(name = "card_transactions")
@IdClass(CardTransaction.Key.class)
public class CardTransaction {

    @Id
    @Column(name = "operation_id")
    private UUID operationId;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "type")
    private OperationType type;

    @Column(name = "transaction_id")
    private UUID transactionId;

    @Column(name = "card_id", nullable = false)
    private UUID cardId;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "currency", nullable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private OperationStatus status;

    @Column(name = "refusal_code")
    private String refusalCode;

    @Column(name = "merchant_id")
    private String merchantId;

    @Column(name = "balance_after_cents")
    private Long balanceAfterCents;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected CardTransaction() {
        // for JPA
    }

    public UUID getOperationId() {
        return operationId;
    }

    public OperationType getType() {
        return type;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getCardId() {
        return cardId;
    }

    public long getAmountCents() {
        return amountCents;
    }

    public String getCurrency() {
        return currency;
    }

    public OperationStatus getStatus() {
        return status;
    }

    public String getRefusalCode() {
        return refusalCode;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public Long getBalanceAfterCents() {
        return balanceAfterCents;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    /** The composite primary key (operation_id, type). */
    public static class Key implements Serializable {

        private UUID operationId;
        private OperationType type;

        protected Key() {
            // for JPA
        }

        public Key(UUID operationId, OperationType type) {
            this.operationId = operationId;
            this.type = type;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(operationId, key.operationId) && type == key.type;
        }

        @Override
        public int hashCode() {
            return Objects.hash(operationId, type);
        }
    }
}
