package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The issuer's answer (contracts/switch-issuer.yaml, AuthorizationResponse).
 * Empty fields are not sent: no "refusalCode" for an approved payment,
 * no "authorizationCode" for a refused one. Never the full card number.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AuthorizationResponse(UUID transactionId, AuthorizationStatus status, RefusalCode refusalCode,
                                    String authorizationCode, String maskedPan, Instant respondedAt) {

    /**
     * Built from the stored decision, so a duplicate request gets exactly the same
     * status, refusal code, authorization code and masked PAN as the first one.
     */
    public static AuthorizationResponse of(Authorization authorization, Instant respondedAt) {
        return new AuthorizationResponse(authorization.getTransactionId(), authorization.getStatus(),
                authorization.getRefusalCode(), authorization.getAuthorizationCode(),
                authorization.getPanMasked(), respondedAt);
    }
}
