package com.cartati.issuer.authorization.domain;

/**
 * Life of an account (column accounts.status, CFL-75).
 * <ul>
 *   <li>ACTIVE: open, the cards on it can pay.</li>
 *   <li>CLOSED: closed for good. A prepaid account is closed by card-service when its card is (CFL-123): every
 *       payment is then refused, nothing is credited.</li>
 * </ul>
 */
public enum AccountStatus {
    ACTIVE, CLOSED
}
