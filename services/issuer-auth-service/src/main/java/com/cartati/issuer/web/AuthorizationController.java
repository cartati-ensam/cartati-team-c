package com.cartati.issuer.web;

import java.util.UUID;

import org.slf4j.MDC;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.dto.AuthorizationRequest;
import com.cartati.issuer.dto.AuthorizationResponse;
import com.cartati.issuer.service.AuthorizationService;

import jakarta.validation.Valid;

/**
 * The API the switch calls (contracts/switch-issuer.yaml). Called by switch-service only.
 * A refused payment is a normal answer: 200 with status REFUSEE and a refusalCode.
 * Errors: 400 invalid request, 404 unknown transaction, 409 same transactionId with other data.
 *
 * The request body (PAN, CVV, OTP) is never logged. The transactionId is put in the MDC,
 * so every log line of this payment carries txn=<transactionId>.
 */
@RestController
@RequestMapping("/api/issuer/authorizations")
public class AuthorizationController {

    private final AuthorizationService authorizations;

    public AuthorizationController(AuthorizationService authorizations) {
        this.authorizations = authorizations;
    }

    /** Decide a payment. Idempotent on transactionId: a duplicate gets the stored answer. */
    @PostMapping
    public AuthorizationResponse authorize(@Valid @RequestBody AuthorizationRequest request) {
        try (MDC.MDCCloseable txn = MDC.putCloseable("transactionId", request.transactionId().toString())) {
            return authorizations.authorize(request);
        }
    }

    /** What was decided for this payment. Read-only (used by the switch after a timeout). */
    @GetMapping("/{transactionId}")
    public AuthorizationResponse get(@PathVariable UUID transactionId) {
        try (MDC.MDCCloseable txn = MDC.putCloseable("transactionId", transactionId.toString())) {
            return authorizations.find(transactionId);
        }
    }
}
