package com.cartati.issuer.authorization.dto;

import java.util.UUID;

import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.AccountStatus;
import com.cartati.issuer.authorization.domain.AccountType;

/**
 * An account as the cardholder app shows it (CFL-75). Amounts in cents.
 * availableMinor = balanceMinor − holdMinor: what the cardholder can still spend.
 * The owner and the agent are not returned: the app does not need them.
 */
public record AccountResponse(
        UUID id,
        AccountType type,
        AccountStatus status,
        long balanceMinor,
        long holdMinor,
        long availableMinor,
        String currency) {

    public static AccountResponse of(Account account) {
        return new AccountResponse(account.getId(), account.getAccountType(), account.getStatus(),
                account.balance().amountMinor(), account.hold().amountMinor(),
                account.available().amountMinor(), account.getCurrency());
    }
}
