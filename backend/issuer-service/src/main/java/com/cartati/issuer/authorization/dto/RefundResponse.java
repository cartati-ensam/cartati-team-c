package com.cartati.issuer.authorization.dto;

import java.time.Instant;
import java.util.UUID;

import com.cartati.issuer.authorization.domain.RefusalCode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Answer to a refund (CFL-110).
 *
 * @param refusalCode only when status is REFUSEE
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RefundResponse(
        UUID refundId,
        UUID transactionId,
        Status status,
        long amountMinor,
        RefusalCode refusalCode,
        Instant respondedAt) {

    public enum Status { REMBOURSEE, REFUSEE }

    /** The money is on the account, now or since an earlier call with this refundId. */
    public static RefundResponse credited(RefundRequest request, Instant now) {
        return new RefundResponse(request.refundId(), request.transactionId(), Status.REMBOURSEE,
                request.amountMinor(), null, now);
    }

    /** The account stayed busy: nothing was credited nor stored, the same refundId can be sent again. */
    public static RefundResponse accountBusy(RefundRequest request, Instant now) {
        return new RefundResponse(request.refundId(), request.transactionId(), Status.REFUSEE,
                request.amountMinor(), RefusalCode.BANQUE_INDISPONIBLE, now);
    }
}
