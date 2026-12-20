package com.cartati.issuer.authorization.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.CloseAccountRequest;
import com.cartati.issuer.authorization.dto.CloseAccountResponse;
import com.cartati.issuer.authorization.service.AccountClosureService;

import jakarta.validation.Valid;

/**
 * POST /internal/v1/accounts/{accountId}/close (CFL-123, contract issuer-service.provides-to.card-service).
 * Internal: /internal/** is not routed by the gateway; only card-service calls it, through Eureka. No X-User-Id:
 * card-service has already checked that the caller is an agent.
 * 200 closed (now or before), 400 invalid, 404 unknown account, 409 HOLD_PENDING / ACCOUNT_CLOSED,
 * 422 ACCOUNT_NOT_PREPAID / TARGET_NOT_SAME_OWNER / TARGET_NOT_ALLOWED.
 */
@RestController
@RequestMapping("/internal/v1/accounts")
public class InternalAccountController {

    private final AccountClosureService closures;

    public InternalAccountController(AccountClosureService closures) {
        this.closures = closures;
    }

    @PostMapping("/{accountId}/close")
    public CloseAccountResponse close(@PathVariable UUID accountId, @Valid @RequestBody CloseAccountRequest request) {
        return closures.close(accountId, request);
    }
}
