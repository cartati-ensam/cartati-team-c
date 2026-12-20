package com.cartati.issuer.authorization.domain;

/**
 * Kind of account (column accounts.account_type).
 * <ul>
 *   <li>CHECKING: account of a classic card.</li>
 *   <li>PREPAID: account of a prepaid card. No overdraft: the database refuses a negative balance,
 *       and a reservation above the balance (CFL-122).</li>
 * </ul>
 */
public enum AccountType {
    CHECKING, PREPAID
}
