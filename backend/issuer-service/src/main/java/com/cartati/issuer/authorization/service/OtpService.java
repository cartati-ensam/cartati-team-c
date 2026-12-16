package com.cartati.issuer.authorization.service;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

import com.cartati.issuer.authorization.config.OtpProperties;
import com.cartati.issuer.authorization.domain.OtpChallenge;

/**
 * Draws, hashes and checks the one-time codes of online payments (CFL-81). No database here.
 *
 * The code is hashed with HMAC-SHA256 and a secret key (OTP_HMAC_SECRET). A plain hash would
 * not be enough: there are only 1,000,000 codes, so whoever steals the database could hash
 * them all in a second and find the code. Without the key, the hash tells nothing.
 *
 * The transactionId is part of the hashed text, so the same code gives a different hash for
 * another payment: a hash copied from one payment is useless for another one.
 *
 * Never log, store or return the code itself: it only exists in the memory of one request.
 */
@Service
public class OtpService {

    private static final String ALGORITHM = "HmacSHA256";

    private final SecretKeySpec key;
    private final OtpCodeGenerator generator;

    public OtpService(OtpProperties properties, OtpCodeGenerator generator) {
        this.key = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), ALGORITHM);
        this.generator = generator;
    }

    /** A new 6-digit code, to give to the cardholder and to hash. Never log it. */
    public String generate() {
        return generator.next();
    }

    /** The value stored in otp_challenges.code_hash: 64 hexadecimal characters. */
    public String hash(UUID transactionId, String code) {
        return HexFormat.of().formatHex(hmac(transactionId + ":" + code));
    }

    /**
     * True when the typed code is the one of this challenge. The two hashes are compared in
     * constant time (MessageDigest.isEqual): a normal comparison stops at the first different
     * character, and that time difference could help guess the hash. Expiry and attempts are
     * not checked here: the caller does it, with the clock and under the lock.
     */
    public boolean matches(OtpChallenge challenge, String typedCode) {
        if (typedCode == null || typedCode.isBlank()) {
            return false;
        }
        byte[] expected = challenge.getCodeHash().getBytes(StandardCharsets.US_ASCII);
        byte[] actual = hash(challenge.getTransactionId(), typedCode).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private byte[] hmac(String text) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);   // a Mac is not thread-safe: one per call
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            // HmacSHA256 is part of every Java runtime: this cannot happen with a valid key
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }
}
