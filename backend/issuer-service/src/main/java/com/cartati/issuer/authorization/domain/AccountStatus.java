package com.cartati.issuer.authorization.domain;

/**
 * Life of an account (column accounts.status, CFL-75).
 * <ul>
 *   <li>ACTIVE: open, the cards on it can pay.</li>
 *   <li>CLOSED: closed by the bank. No endpoint closes an account yet.</li>
 * </ul>
 */
public enum AccountStatus {
    ACTIVE, CLOSED
}
