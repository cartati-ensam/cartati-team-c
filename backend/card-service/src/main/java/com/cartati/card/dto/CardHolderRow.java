package com.cartati.card.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;

/**
 * One line of the agent's client list (CFL-155). Masked numbers only, never a full number.
 *
 * @param latestCardAt when the newest card was issued, null if the holder has no card
 */
public record CardHolderRow(UUID id, UUID userId, String firstName, String lastName, String phoneNumber,
                            int cardsCount, List<String> maskedPans, Instant latestCardAt, Instant createdAt) {

    /** @param cards the holder's cards, newest first */
    public static CardHolderRow from(CardHolder holder, List<Card> cards) {
        return new CardHolderRow(holder.getId(), holder.getUserId(), holder.getFirstName(), holder.getLastName(),
                holder.getPhoneNumber(), cards.size(), cards.stream().map(Card::getPanMasked).toList(),
                cards.isEmpty() ? null : cards.get(0).getCreatedAt(), holder.getCreatedAt());
    }
}
