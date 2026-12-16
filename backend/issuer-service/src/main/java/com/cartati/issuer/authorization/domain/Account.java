package com.cartati.issuer.authorization.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * The money of a cardholder: the only place in CARTATI that holds a balance.
 * Money is in cents (long), never double.
 *
 * CFL-74 only READS the account (rule 4: enough money?). The debit itself is CFL-75,
 * in the same locked transaction (SELECT ... FOR UPDATE, see AccountRepository).
 */
@Entity
@Table(name = "accounts")
public class Account {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false)
    private AccountType accountType;

    @Column(name = "balance_cents", nullable = false)
    private long balanceCents;

    @Column(name = "hold_cents", nullable = false)
    private long holdCents;          // reserved money, not yet captured

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Account() {
        // for JPA
    }

    /** Money that can still be spent: balance minus what is already reserved. */
    public long availableCents() {
        return balanceCents - holdCents;
    }

    /** Rule 4: is there enough money for this amount? No overdraft, for CHECKING as for PREPAID. */
    public boolean canPay(long amountCents) {
        return availableCents() >= amountCents;
    }

    public UUID getId() {
        return id;
    }

    public AccountType getAccountType() {
        return accountType;
    }

    public long getBalanceCents() {
        return balanceCents;
    }

    public long getHoldCents() {
        return holdCents;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
