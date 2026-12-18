package com.cartati.issuer.authorization.web;

import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.PendingOtpResponse;
import com.cartati.issuer.authorization.exception.UnauthenticatedException;
import com.cartati.issuer.authorization.service.PendingOtpService;

/**
 * GET /api/issuer/otp/pending (CFL-84, ISS-06, screen C-07), through the gateway, which keeps it for the
 * CLIENT role and sets X-User-Id from the JWT.
 * <ul>
 *   <li>200: the newest code waiting for this user.</li>
 *   <li>204: nothing pending (or only the codes of other people: never say more).</li>
 *   <li>401: no X-User-Id.</li>
 * </ul>
 * Cache-Control: no-store on both answers, so no browser or proxy keeps the code.
 */
@RestController
public class OtpController {

    private static final String USER_ID = "X-User-Id";

    private final PendingOtpService pending;

    public OtpController(PendingOtpService pending) {
        this.pending = pending;
    }

    @GetMapping("/api/issuer/otp/pending")
    public ResponseEntity<PendingOtpResponse> pending(@RequestHeader(name = USER_ID, required = false) UUID userId) {
        if (userId == null) {
            throw new UnauthenticatedException();
        }
        return pending.find(userId)
                .map(code -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(code))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }
}
