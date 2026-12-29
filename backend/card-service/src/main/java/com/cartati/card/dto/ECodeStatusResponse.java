package com.cartati.card.dto;

/**
 * CFL-167: what the app needs to know before asking for the e-code.
 *
 * @param set    the holder already has an e-code
 * @param locked it is locked after 5 wrong tries: only the agency can reset it
 */
public record ECodeStatusResponse(boolean set, boolean locked) {
}
