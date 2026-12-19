package com.cartati.card.domain;

/**
 * Status of a card.
 * <ul>
 *   <li>ACTIVE: can pay.</li>
 *   <li>BLOCKED: blocked by its holder, temporary: can go back to ACTIVE.</li>
 *   <li>OPPOSED: opposition (lost, stolen, fraud): final, never ACTIVE again.</li>
 *   <li>CLOSED: closed card (prepaid card closed, or virtual card past its validity, Sprint 2): final.
 *       Set by the system ({@link Card#expire()}), never by a holder's move.</li>
 * </ul>
 */
public enum CardStatus {
    ACTIVE, BLOCKED, OPPOSED, CLOSED;

    /** The moves a holder can make. Staying on the same status is not a move. */
    public boolean canMoveTo(CardStatus target) {
        return switch (this) {
            case ACTIVE -> target == BLOCKED || target == OPPOSED;
            case BLOCKED -> target == ACTIVE || target == OPPOSED;
            case OPPOSED, CLOSED -> false;
        };
    }
}
