package com.cartati.issuer.authorization.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.cartati.common.money.Money;

class LedgerEntryTest {

    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");

    @Test
    void a_debit_uses_the_transaction_id_as_operation_id() {
        UUID account = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();

        LedgerEntry entry = LedgerEntry.debit(account, transaction, Money.mad(20_000), NOW);

        assertThat(entry.getAccountId()).isEqualTo(account);
        assertThat(entry.getTransactionId()).isEqualTo(transaction);
        assertThat(entry.getOperationId()).isEqualTo(transaction);
        assertThat(entry.getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entry.getAmountCents()).isEqualTo(20_000L);
        assertThat(entry.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void a_deposit_uses_the_deposit_id_as_operation_id_and_has_no_transaction() {
        UUID account = UUID.randomUUID();
        UUID deposit = UUID.randomUUID();

        LedgerEntry entry = LedgerEntry.deposit(account, deposit, Money.mad(100_000), NOW);

        assertThat(entry.getAccountId()).isEqualTo(account);
        assertThat(entry.getTransactionId()).isNull();
        assertThat(entry.getOperationId()).isEqualTo(deposit);
        assertThat(entry.getEntryType()).isEqualTo(LedgerEntryType.DEPOSIT);
        assertThat(entry.getAmountCents()).isEqualTo(100_000L);
        assertThat(entry.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void the_two_lines_of_a_top_up_share_the_operation_id_and_have_no_transaction() {
        UUID source = UUID.randomUUID();
        UUID prepaid = UUID.randomUUID();
        UUID topup = UUID.randomUUID();

        LedgerEntry out = LedgerEntry.topupDebit(source, topup, Money.mad(20_000), NOW);
        LedgerEntry in = LedgerEntry.topup(prepaid, topup, Money.mad(20_000), NOW);

        assertThat(out.getEntryType()).isEqualTo(LedgerEntryType.TOPUP_DEBIT);
        assertThat(out.getAccountId()).isEqualTo(source);
        assertThat(in.getEntryType()).isEqualTo(LedgerEntryType.TOPUP);
        assertThat(in.getAccountId()).isEqualTo(prepaid);
        assertThat(out.getOperationId()).isEqualTo(in.getOperationId()).isEqualTo(topup);
        assertThat(out.getTransactionId()).isNull();
        assertThat(in.getTransactionId()).isNull();
    }

    @Test
    void a_refund_uses_the_refund_id_as_operation_id_and_keeps_the_payment() {
        UUID account = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        UUID refund = UUID.randomUUID();

        LedgerEntry entry = LedgerEntry.refund(account, payment, refund, Money.mad(5_000), NOW);

        assertThat(entry.getEntryType()).isEqualTo(LedgerEntryType.REFUND);
        assertThat(entry.getAccountId()).isEqualTo(account);
        assertThat(entry.getTransactionId()).isEqualTo(payment);
        assertThat(entry.getOperationId()).isEqualTo(refund);
        assertThat(entry.getAmountCents()).isEqualTo(5_000L);
        assertThat(entry.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void a_reversal_copies_its_debit() {
        LedgerEntry debit = LedgerEntry.debit(UUID.randomUUID(), UUID.randomUUID(), Money.mad(20_000), NOW);

        LedgerEntry reversal = LedgerEntry.reversalOf(debit, NOW.plusSeconds(3));

        assertThat(reversal.getId()).isNotEqualTo(debit.getId());
        assertThat(reversal.getAccountId()).isEqualTo(debit.getAccountId());
        assertThat(reversal.getTransactionId()).isEqualTo(debit.getTransactionId());
        assertThat(reversal.getOperationId()).isEqualTo(debit.getOperationId());
        assertThat(reversal.getEntryType()).isEqualTo(LedgerEntryType.REVERSAL);
        assertThat(reversal.getAmountCents()).isEqualTo(20_000L);
        assertThat(reversal.getCreatedAt()).isEqualTo(NOW.plusSeconds(3));
    }

    @Test
    void only_a_debit_can_be_reversed() {
        LedgerEntry deposit = LedgerEntry.deposit(UUID.randomUUID(), UUID.randomUUID(), Money.mad(1), NOW);

        assertThatThrownBy(() -> LedgerEntry.reversalOf(deposit, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_capture_and_a_release_keep_the_ids_of_the_payment_and_never_exceed_it() {   // CFL-159
        LedgerEntry debit = LedgerEntry.debit(UUID.randomUUID(), UUID.randomUUID(), Money.mad(200), NOW);

        LedgerEntry capture = LedgerEntry.capture(debit, Money.mad(150), NOW);
        LedgerEntry release = LedgerEntry.release(debit, Money.mad(50), NOW);

        assertThat(capture.getEntryType()).isEqualTo(LedgerEntryType.CAPTURE);
        assertThat(release.getEntryType()).isEqualTo(LedgerEntryType.RELEASE);
        for (LedgerEntry line : java.util.List.of(capture, release)) {
            assertThat(line.getAccountId()).isEqualTo(debit.getAccountId());
            assertThat(line.getOperationId()).isEqualTo(debit.getTransactionId());
            assertThat(line.getTransactionId()).isEqualTo(debit.getTransactionId());
        }
        assertThatThrownBy(() -> LedgerEntry.capture(debit, Money.mad(201), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LedgerEntry.release(capture, Money.mad(1), NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_deposit_line_is_always_positive() {
        assertThatThrownBy(() -> LedgerEntry.deposit(UUID.randomUUID(), UUID.randomUUID(), Money.mad(0), NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_ledger_amount_is_always_positive() {
        assertThatThrownBy(() -> LedgerEntry.debit(UUID.randomUUID(), UUID.randomUUID(), Money.mad(0), NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
