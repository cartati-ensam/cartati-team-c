package com.cartati.card.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional body of block / unblock / oppose.
 *
 * @param reason why, e.g. "carte perdue". Sent in card.status.changed. No personal data.
 */
public record StatusChangeRequest(@Size(max = 200) String reason) {
}
