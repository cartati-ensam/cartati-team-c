package com.cartati.issuer.authorization.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.cartati.issuer.authorization.domain.OtpChallenge;

/**
 * One-time codes of online payments (CFL-81).
 * findByTransactionId answers "which code was asked for this payment?" when the
 * acquirer sends the same transactionId again with the otp.
 */
public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, UUID> {

    Optional<OtpChallenge> findByTransactionId(UUID transactionId);
}
