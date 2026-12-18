package com.cartati.card.dto;

/**
 * The counters of the agent's dashboard (CFL-155). "This month" is the current calendar month in UTC.
 *
 * @param clients              all cardholders
 * @param createdThisMonth     cardholders created this month
 * @param cardsIssuedThisMonth cards issued this month
 * @param opposedCards         cards in opposition, all time
 */
public record CardHolderStats(long clients, long createdThisMonth, long cardsIssuedThisMonth, long opposedCards) {
}
