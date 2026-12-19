package com.cartati.issuer.authorization.web;

import org.slf4j.MDC;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.RefundRequest;
import com.cartati.issuer.authorization.dto.RefundResponse;
import com.cartati.issuer.authorization.service.RefundService;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Tracer;
import jakarta.validation.Valid;

/**
 * POST /api/issuer/refunds (CFL-110): gives a payment back, in full or in part. Called by switch-service only.
 * 200 REMBOURSEE (also for a retry), 200 REFUSEE + BANQUE_INDISPONIBLE when the account stays busy,
 * 400 invalid, 404 unknown transaction, 409 refundId reused, payment not approved, or more than the payment.
 * The transactionId is put in the trace and in the logs, like in {@link AuthorizationController}.
 */
@RestController
@RequestMapping("/api/issuer/refunds")
public class RefundController {

    private final RefundService refunds;
    private final Tracer tracer;

    public RefundController(RefundService refunds, Tracer tracer) {
        this.refunds = refunds;
        this.tracer = tracer;
    }

    @PostMapping
    public RefundResponse refund(@Valid @RequestBody RefundRequest request) {
        String id = request.transactionId().toString();
        try (BaggageInScope baggage = tracer.createBaggageInScope(AuthorizationController.TRANSACTION_ID, id);
             MDC.MDCCloseable txn = MDC.putCloseable(AuthorizationController.TRANSACTION_ID, id)) {
            return refunds.refund(request);
        }
    }
}
