package com.cartati.issuer.authorization.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.TopUpRequest;
import com.cartati.issuer.authorization.dto.TopUpResponse;
import com.cartati.issuer.authorization.exception.InvalidHeaderException;
import com.cartati.issuer.authorization.exception.UnauthenticatedException;
import com.cartati.issuer.authorization.service.TopUpService;

import jakarta.validation.Valid;

/**
 * POST /api/issuer/prepaid/{cardId}/topup (CFL-121, ISS-03): the cardholder moves money from a current account
 * to a prepaid card. Through the gateway (route /api/issuer/prepaid/**), which sets X-User-Id.
 * Header Idempotency-Key (a UUID) required: it is the topupId.
 * 200, 400 invalid, 401 no X-User-Id, 403 not the owner of both accounts, 404 unknown card or account,
 * 409 same key with another top-up, 422 INSUFFICIENT_FUNDS / MAX_BALANCE_EXCEEDED / ACCOUNT_CLOSED.
 */
@RestController
@RequestMapping("/api/issuer/prepaid")
public class PrepaidController {

    private final TopUpService topUps;

    public PrepaidController(TopUpService topUps) {
        this.topUps = topUps;
    }

    @PostMapping("/{cardId}/topup")
    public TopUpResponse topUp(@PathVariable UUID cardId,
                               @RequestHeader(name = AccountController.USER_ID, required = false) UUID userId,
                               @RequestHeader(name = AccountController.IDEMPOTENCY_KEY, required = false) UUID topupId,
                               @Valid @RequestBody TopUpRequest request) {
        if (userId == null) {
            throw new UnauthenticatedException();
        }
        if (topupId == null) {
            throw new InvalidHeaderException(AccountController.IDEMPOTENCY_KEY);
        }
        return topUps.topUp(userId, cardId, topupId, request);
    }
}
