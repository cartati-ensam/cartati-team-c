package com.cartati.card.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Sent by the agent screen right after it created the user in user-service (POST /api/users).
 * Name and phone are the same values as in user-service: card-service keeps a copy for the agent's search.
 *
 * @param userId      the user's id in user-service (users.id)
 * @param phoneNumber 10 digits, the same rule as user-service
 */
public record CreateCardHolderRequest(
        @NotNull UUID userId,
        @NotBlank @Size(max = 100) String firstName,
        @NotBlank @Size(max = 100) String lastName,
        @NotNull @Pattern(regexp = "^[0-9]{10}$") String phoneNumber) {
}
