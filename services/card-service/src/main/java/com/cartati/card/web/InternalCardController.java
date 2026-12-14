package com.cartati.card.web;

import org.slf4j.MDC;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.dto.CardVerificationRequest;
import com.cartati.card.dto.CardVerificationResponse;
import com.cartati.card.service.CardVerificationService;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Tracer;
import jakarta.validation.Valid;

/**
 * Internal endpoints, called by issuer-auth-service only (through Eureka, lb://card-service).
 * /internal/** is NOT routed by gateway-service.
 * POST and not GET: the PAN must never appear in a URL, because URLs end up in logs.
 */
@RestController
@RequestMapping("/internal/v1/cards")
public class InternalCardController {

    static final String TRANSACTION_ID = "transactionId";

    private final CardVerificationService verification;
    private final Tracer tracer;

    public InternalCardController(CardVerificationService verification, Tracer tracer) {
        this.verification = verification;
        this.tracer = tracer;
    }

    /**
     * The live card check (contracts/issuer-card.yaml). Always 200 when the request is well formed:
     * a refused card is a normal answer, read from "result". 400 for a malformed request.
     */
    @PostMapping("/verify")
    public CardVerificationResponse verify(@Valid @RequestBody CardVerificationRequest request) {
        String transactionId = request.transactionId().toString();
        // CFL-54: the body's transactionId goes into the trace (Zipkin tag transactionId=<id>), even when
        // the caller did not send the header. Only this id: never the PAN, CVV or anything about the card.
        // The MDC line keeps txn=<id> in the logs when tracing is turned off.
        try (BaggageInScope baggage = tracer.createBaggageInScope(TRANSACTION_ID, transactionId);
             MDC.MDCCloseable txn = MDC.putCloseable(TRANSACTION_ID, transactionId)) {
            return verification.verify(request);
        }
    }
}
