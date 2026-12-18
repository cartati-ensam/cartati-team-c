package com.cartati.issuer.authorization.web;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.AccountResponse;
import com.cartati.issuer.authorization.dto.CreateAccountRequest;
import com.cartati.issuer.authorization.exception.InvalidHeaderException;
import com.cartati.issuer.authorization.exception.UnauthenticatedException;
import com.cartati.issuer.authorization.service.AccountService;

import jakarta.validation.Valid;

/**
 * Accounts and balances (CFL-75), called through the gateway, which checks the JWT and sets X-User-Id.
 * The gateway already keeps POST for the AGENT and ADMIN roles; issuer-service does not receive the role.
 * <ul>
 *   <li>POST /api/issuer/accounts: an agent opens an account. Header Idempotency-Key required.
 *       201, 400 invalid, 401 no X-User-Id, 409 same key with other data.</li>
 *   <li>GET /api/issuer/accounts/{accountId}: the owner reads the balance.
 *       200, 401 no X-User-Id, 403 not the owner, 404 unknown.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/issuer/accounts")
public class AccountController {

    static final String USER_ID = "X-User-Id";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final int MAX_KEY_LENGTH = 64;   // accounts.idempotency_key VARCHAR(64)

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<AccountResponse> open(@RequestHeader(name = USER_ID, required = false) UUID agentId,
                                                @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String key,
                                                @Valid @RequestBody CreateAccountRequest request) {
        if (agentId == null) {
            throw new UnauthenticatedException();
        }
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new InvalidHeaderException(IDEMPOTENCY_KEY);
        }
        AccountResponse account = accounts.open(agentId, key, request);
        return ResponseEntity.created(URI.create("/api/issuer/accounts/" + account.id())).body(account);
    }

    @GetMapping("/{accountId}")
    public AccountResponse get(@PathVariable UUID accountId,
                               @RequestHeader(name = USER_ID, required = false) UUID userId) {
        if (userId == null) {
            throw new UnauthenticatedException();
        }
        return accounts.find(accountId, userId);
    }
}
