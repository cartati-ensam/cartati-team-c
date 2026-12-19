package com.cartati.issuer.authorization.service;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.issuer.authorization.repository.OtpChallengeRepository;

/**
 * Wipes the encrypted codes that expired without being used (CFL-84): a cardholder who leaves the merchant
 * page never sends a code, so the payment is never decided and its code would stay. Every minute.
 * A decided payment wipes its own code at once (AuthorizationService).
 */
@Component
@ConditionalOnProperty(name = "cartati.otp-cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class OtpCodeCleanup {

    private static final Logger log = LoggerFactory.getLogger(OtpCodeCleanup.class);

    private final OtpChallengeRepository challenges;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public OtpCodeCleanup(OtpChallengeRepository challenges, TransactionTemplate transaction, Clock clock) {
        this.challenges = challenges;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${cartati.otp-cleanup.every:PT60S}")
    public void forgetExpiredCodes() {
        Integer wiped = transaction.execute(status -> challenges.forgetExpiredCodes(clock.instant()));
        if (wiped != null && wiped > 0) {
            log.info("Codes OTP expirés effacés : {}", wiped);
        }
    }
}
