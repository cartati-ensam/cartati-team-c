package com.cartati.issuer.reconciliation.domain;

/**
 * Why the authorization module did not debit a CAPTURE line of the clearing file (CFL-160). Shown in the report,
 * stored in discrepancies.refusal_reason (V101).
 */
public enum RefusalReason {
    UNKNOWN_PAYMENT,
    /** Refused, or never confirmed with its one-time code. */
    NOT_APPROVED,
    REVERSED,
    /** Captured too late: the reservation had expired. */
    RELEASED,
    ABOVE_AUTHORIZED_AMOUNT,
    OTHER_CURRENCY,
    /** Already debited, with another amount. */
    OTHER_AMOUNT
}
