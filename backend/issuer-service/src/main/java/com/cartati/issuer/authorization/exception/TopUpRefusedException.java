package com.cartati.issuer.authorization.exception;

/** The top-up breaks a business rule: nothing was debited nor credited. */
public class TopUpRefusedException extends RuntimeException {

    public enum Reason {
        /** 400: the source is not a current account. */
        SOURCE_NOT_CHECKING,
        /** 400: the card is not a prepaid card (its account is a current account). */
        CARD_NOT_PREPAID,
        /** 422: the source or the prepaid account is CLOSED. */
        ACCOUNT_CLOSED,
        /** 422: less available money on the source than the amount. */
        INSUFFICIENT_FUNDS,
        /** 422: the prepaid balance would exceed maxBalanceMinor of the card (identification level). */
        MAX_BALANCE_EXCEEDED,
        /** 422, same code as above: card-service sent no maxBalanceMinor, so the limit cannot be checked. */
        MAX_BALANCE_UNKNOWN
    }

    private final Reason reason;

    public TopUpRefusedException(Reason reason) {
        super("Top-up refused: " + reason);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
