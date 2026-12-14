package com.cartati.card.web;

import org.slf4j.MDC;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.dto.CardVerificationRequest;
import com.cartati.card.dto.CardVerificationResponse;
import com.cartati.card.service.CardVerificationService;

import jakarta.validation.Valid;

/**
 * Internal endpoints, called by issuer-auth-service only (through Eureka, lb://card-service).
 * /internal/** is NOT routed by gateway-service.
 * POST and not GET: the PAN must never appear in a URL, because URLs end up in logs.
 */
@RestController
@RequestMapping("/internal/v1/cards")
public class InternalCardController {

    private final CardVerificationService verification;

    public InternalCardController(CardVerificationService verification) {
        this.verification = verification;
    }

    /**
     * The live card check (contracts/issuer-card.yaml). Always 200 when the request is well formed:
     * a refused card is a normal answer, read from "result". 400 for a malformed request.
     */
    @PostMapping("/verify")
    public CardVerificationResponse verify(@Valid @RequestBody CardVerificationRequest request) {
        // the log pattern prints txn=<transactionId>, so every log line of this check can be traced
        try (MDC.MDCCloseable txn = MDC.putCloseable("transactionId", request.transactionId().toString())) {
            return verification.verify(request);
        }
    }
}
