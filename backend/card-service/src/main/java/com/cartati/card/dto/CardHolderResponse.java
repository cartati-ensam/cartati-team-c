package com.cartati.card.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.card.domain.CardHolder;

public record CardHolderResponse(UUID id, UUID userId, String firstName, String lastName, String phoneNumber,
                                 Instant createdAt) {

    public static CardHolderResponse from(CardHolder holder) {
        return new CardHolderResponse(holder.getId(), holder.getUserId(), holder.getFirstName(),
                holder.getLastName(), holder.getPhoneNumber(), holder.getCreatedAt());
    }
}
