package com.cartati.issuer.authorization.exception;

/** The prepaid account cannot be closed (CFL-123): nothing was paid out, nothing changed. */
public class AccountClosureRefusedException extends RuntimeException {

    public enum Reason {
        /** 422: a current account, not a prepaid one. */
        ACCOUNT_NOT_PREPAID,
        /** 409: a payment is approved but not captured yet; the agent retries later. */
        HOLD_PENDING,
        /** 409: closed some other way, without a record of its payout. */
        ACCOUNT_CLOSED,
        /** 422: the receiving account belongs to another holder. */
        TARGET_NOT_SAME_OWNER,
        /** 422: the receiving account is the same one, not a current account, closed, or in another currency. */
        TARGET_NOT_ALLOWED
    }

    private final Reason reason;

    public AccountClosureRefusedException(Reason reason) {
        super("Account closure refused: " + reason);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
