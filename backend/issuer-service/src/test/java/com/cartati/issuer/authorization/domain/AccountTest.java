package com.cartati.issuer.authorization.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.cartati.common.money.Money;

/** The account's money rules (CFL-75), without database. */
class AccountTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");

    @Test
    void a_new_account_is_active_empty_and_keeps_its_owner_and_agent() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key-1", NOW);

        assertThat(account.getId()).isNotNull();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.balance()).isEqualTo(Money.mad(0));
        assertThat(account.hold()).isEqualTo(Money.mad(0));
        assertThat(account.available()).isEqualTo(Money.mad(0));
        assertThat(account.getOwnerUserId()).isEqualTo(OWNER);
        assertThat(account.getAgentId()).isEqualTo(AGENT);
        assertThat(account.getIdempotencyKey()).isEqualTo("key-1");
        assertThat(account.isOwnedBy(OWNER)).isTrue();
        assertThat(account.isOwnedBy(AGENT)).isFalse();
    }

    @Test
    void a_currency_that_does_not_exist_is_refused() {
        assertThatThrownBy(() -> Account.open(OWNER, AccountType.CHECKING, "XXZ", AGENT, "key", NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void an_account_without_owner_or_agent_is_refused() {
        assertThatThrownBy(() -> Account.open(null, AccountType.CHECKING, "MAD", AGENT, "key", NOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Account.open(OWNER, AccountType.CHECKING, "MAD", null, "key", NOW))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void an_empty_account_cannot_pay_but_can_pay_nothing_more() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThat(account.canPay(Money.mad(1))).isFalse();
        assertThat(account.canPay(Money.mad(0))).isTrue();
    }

    @Test
    void reserving_more_than_available_is_refused_and_changes_nothing() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThatThrownBy(() -> account.reserve(Money.mad(1))).isInstanceOf(IllegalStateException.class);
        assertThat(account.hold()).isEqualTo(Money.mad(0));
    }

    @Test
    void a_reservation_must_be_positive() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThatThrownBy(() -> account.reserve(Money.mad(0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.reserve(Money.mad(-5))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void the_account_only_pays_in_its_currency() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThat(account.holds("MAD")).isTrue();
        assertThat(account.holds("EUR")).isFalse();
    }

    @Test
    void a_release_gives_the_reserved_money_back_and_does_not_move_the_balance() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(100_000));
        account.reserve(Money.mad(30_000));

        account.release(Money.mad(20_000));

        assertThat(account.hold()).isEqualTo(Money.mad(10_000));
        assertThat(account.balance()).isEqualTo(Money.mad(100_000));
    }

    @Test
    void a_release_is_positive_and_never_more_than_what_is_reserved() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(100_000));
        account.reserve(Money.mad(30_000));

        assertThatThrownBy(() -> account.release(Money.mad(0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.release(Money.mad(30_001))).isInstanceOf(IllegalStateException.class);
        assertThat(account.hold()).isEqualTo(Money.mad(30_000));
    }

    @Test
    void a_deposit_raises_the_balance_and_the_available_money_not_the_hold() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        account.deposit(Money.mad(100_000));
        account.reserve(Money.mad(30_000));
        account.deposit(Money.mad(5_000));

        assertThat(account.balance()).isEqualTo(Money.mad(105_000));
        assertThat(account.hold()).isEqualTo(Money.mad(30_000));
        assertThat(account.available()).isEqualTo(Money.mad(75_000));
    }

    @Test
    void a_deposit_must_be_positive_and_in_the_account_currency() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThatThrownBy(() -> account.deposit(Money.mad(0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.deposit(Money.mad(-5))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.deposit(Money.ofMinor(100, "EUR")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(account.balance()).isEqualTo(Money.mad(0));
    }

    @Test
    void a_withdrawal_lowers_the_balance_and_never_takes_reserved_money() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(100_000));
        account.reserve(Money.mad(30_000));

        assertThatThrownBy(() -> account.withdraw(Money.mad(70_001))).isInstanceOf(IllegalStateException.class);
        account.withdraw(Money.mad(70_000));

        assertThat(account.balance()).isEqualTo(Money.mad(30_000));
        assertThat(account.hold()).isEqualTo(Money.mad(30_000));
        assertThat(account.available()).isEqualTo(Money.mad(0));
    }

    @Test
    void a_withdrawal_must_be_positive_and_in_the_account_currency() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(1_000));

        assertThatThrownBy(() -> account.withdraw(Money.mad(0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.withdraw(Money.mad(-5))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.withdraw(Money.ofMinor(100, "EUR")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(account.balance()).isEqualTo(Money.mad(1_000));
    }

    @Test
    void a_capture_ends_the_reservation_and_debits_only_its_amount() {   // CFL-159
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(1_000));
        account.reserve(Money.mad(300));

        account.capture(Money.mad(200), Money.mad(150));

        assertThat(account.balance()).isEqualTo(Money.mad(850));
        assertThat(account.hold()).isEqualTo(Money.mad(100));
    }

    @Test
    void a_wrong_capture_is_refused_and_moves_nothing() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(1_000));
        account.reserve(Money.mad(200));

        assertThatThrownBy(() -> account.capture(Money.mad(200), Money.mad(201)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> account.capture(Money.mad(200), Money.mad(0)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> account.capture(Money.mad(201), Money.mad(201)))   // more than what is reserved
                .isInstanceOf(RuntimeException.class);
        assertThat(account.balance()).isEqualTo(Money.mad(1_000));
        assertThat(account.hold()).isEqualTo(Money.mad(200));
    }

    @Test
    void closing_pays_out_the_whole_balance_once() {   // CFL-123
        Account account = Account.open(OWNER, AccountType.PREPAID, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(300));

        assertThat(account.closeAndPayOut()).isEqualTo(Money.mad(300));

        assertThat(account.balance()).isEqualTo(Money.mad(0));
        assertThat(account.isClosed()).isTrue();
        assertThatThrownBy(account::closeAndPayOut).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> account.deposit(Money.mad(1))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void an_account_with_a_payment_not_captured_cannot_be_closed() {
        Account account = Account.open(OWNER, AccountType.PREPAID, "MAD", AGENT, "key", NOW);
        account.deposit(Money.mad(300));
        account.reserve(Money.mad(100));

        assertThatThrownBy(account::closeAndPayOut).isInstanceOf(IllegalStateException.class);
        assertThat(account.balance()).isEqualTo(Money.mad(300));
        assertThat(account.isClosed()).isFalse();
    }

    @Test
    void a_new_account_is_not_closed() {
        assertThat(Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW).isClosed()).isFalse();
    }

    @Test
    void to_string_shows_neither_the_owner_nor_the_agent() {
        Account account = Account.open(OWNER, AccountType.CHECKING, "MAD", AGENT, "key", NOW);

        assertThat(account.toString()).doesNotContain(OWNER.toString()).doesNotContain(AGENT.toString());
    }
}
