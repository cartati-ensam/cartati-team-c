package com.cartati.issuer.authorization.web;

import java.time.Duration;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.config.ResponseTimeProperties;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.AuthorizationResponse;
import com.cartati.issuer.authorization.service.AuthorizationService;
import com.cartati.issuer.authorization.service.ReversalService;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Tracer;
import jakarta.validation.Valid;

/**
 * The API the switch calls (contracts/switch-issuer.yaml). Called by switch-service only.
 * A refused payment is a normal answer: 200 with status REFUSEE and a refusalCode.
 * Errors: 400 invalid request, 404 unknown transaction, 409 same transactionId with other data.
 *
 * The request body (PAN, CVV, OTP) is never logged. The transactionId is put:
 * <ul>
 *   <li>in the trace (CFL-54): Zipkin tag transactionId=&lt;id&gt;, and sent on to card-service as the
 *       HTTP header "transactionId", so the whole payment is found in Zipkin from its id;</li>
 *   <li>in the MDC, so every log line of this payment carries txn=&lt;id&gt;, even with tracing off.</li>
 * </ul>
 * Only the transactionId goes in the trace: its data travels as plain HTTP headers.
 */
@RestController
@RequestMapping("/api/issuer/authorizations")
public class AuthorizationController {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationController.class);

    static final String TRANSACTION_ID = "transactionId";

    private final AuthorizationService authorizations;
    private final ReversalService reversals;
    private final ResponseTimeProperties responseTime;
    private final Tracer tracer;

    public AuthorizationController(AuthorizationService authorizations, ReversalService reversals,
                                   ResponseTimeProperties responseTime, Tracer tracer) {
        this.authorizations = authorizations;
        this.reversals = reversals;
        this.responseTime = responseTime;
        this.tracer = tracer;
    }

    /** Decide a payment. Idempotent on transactionId: a duplicate gets the stored answer. */
    @PostMapping
    public AuthorizationResponse authorize(@Valid @RequestBody AuthorizationRequest request) {
        String transactionId = request.transactionId().toString();
        try (BaggageInScope baggage = tracer.createBaggageInScope(TRANSACTION_ID, transactionId);
             MDC.MDCCloseable txn = MDC.putCloseable(TRANSACTION_ID, transactionId)) {
            long start = System.nanoTime();
            try {
                return authorizations.authorize(request);
            } finally {
                warnIfTooSlow(Duration.ofNanos(System.nanoTime() - start));
            }
        }
    }

    /** CFL-89. The durations themselves are in /actuator/prometheus (http_server_requests_seconds). */
    private void warnIfTooSlow(Duration duration) {
        if (duration.compareTo(responseTime.budget()) >= 0) {
            log.warn("Autorisation trop lente : {} ms, la limite est {} ms", duration.toMillis(),
                    responseTime.budget().toMillis());
        }
    }

    /**
     * Cancel a payment (CFL-88): sent by the switch after its 3 s timeout, or when the merchant cancels.
     * No body. Always 200 ANNULEE, also for a retry and for a payment not received yet.
     */
    @PostMapping("/{transactionId}/reversal")
    public AuthorizationResponse reverse(@PathVariable UUID transactionId) {
        String id = transactionId.toString();
        try (BaggageInScope baggage = tracer.createBaggageInScope(TRANSACTION_ID, id);
             MDC.MDCCloseable txn = MDC.putCloseable(TRANSACTION_ID, id)) {
            return reversals.reverse(transactionId);
        }
    }

    /** What was decided for this payment. Read-only (used by the switch after a timeout). */
    @GetMapping("/{transactionId}")
    public AuthorizationResponse get(@PathVariable UUID transactionId) {
        String id = transactionId.toString();
        try (BaggageInScope baggage = tracer.createBaggageInScope(TRANSACTION_ID, id);
             MDC.MDCCloseable txn = MDC.putCloseable(TRANSACTION_ID, id)) {
            return authorizations.find(transactionId);
        }
    }
}
