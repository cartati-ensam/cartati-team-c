package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.dto.PendingOtpResponse;
import com.cartati.issuer.authorization.repository.OtpChallengeRepository;
import com.cartati.issuer.authorization.repository.PendingOtpRow;

/**
 * The one-time code a cardholder is waiting for (CFL-84, ISS-06). In CARTATI there is no SMS: the app shows
 * the code, the cardholder types it on the merchant page. Read-only: never decides, never moves money.
 * The code is never logged.
 */
@Service
public class PendingOtpService {

    private static final Logger log = LoggerFactory.getLogger(PendingOtpService.class);

    private final OtpChallengeRepository challenges;
    private final OtpService otp;
    private final Clock clock;

    public PendingOtpService(OtpChallengeRepository challenges, OtpService otp, Clock clock) {
        this.challenges = challenges;
        this.otp = otp;
        this.clock = clock;
    }

    /** The newest code waiting for this user, or empty: nothing pending, or only other people's codes. */
    @Transactional(readOnly = true)
    public Optional<PendingOtpResponse> find(UUID userId) {
        return challenges.findPending(userId, clock.instant(), AuthorizationStatus.OTP_REQUIRED, Limit.of(1))
                .stream().findFirst()
                .flatMap(this::toResponse);
    }

    private Optional<PendingOtpResponse> toResponse(PendingOtpRow row) {
        Optional<String> code = otp.decrypt(row.transactionId(), row.codeEncrypted());
        if (code.isEmpty()) {
            // key changed or value modified: never show a wrong code, the payment will expire
            log.warn("Code OTP illisible pour transactionId={} : rien n'est affiché", row.transactionId());
            return Optional.empty();
        }
        return Optional.of(new PendingOtpResponse(row.transactionId(), code.get(), row.amountCents(),
                row.currency(), row.merchantId(), row.maskedPan(), row.expiresAt()));
    }
}
