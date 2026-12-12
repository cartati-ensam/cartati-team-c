package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/** @param userId the user's id in user-service (users.id) */
public record CreateCardHolderRequest(@NotNull UUID userId) {
}
