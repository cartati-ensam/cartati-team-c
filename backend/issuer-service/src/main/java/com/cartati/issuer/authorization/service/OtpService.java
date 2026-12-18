package com.cartati.issuer.authorization.service;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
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
 * CFL-84: the code is also ENCRYPTED with AES-256-GCM and a second key (OTP_ENCRYPTION_KEY), so that its
 * owner can read it in the app (no SMS in CARTATI). GCM also detects any change of the stored value, and
 * the transactionId is bound to it (associated data): an encrypted code copied onto another payment cannot
 * be read. A new random IV for each code.
 *
 * Never log the code nor store it in clear: only GET /api/issuer/otp/pending gives it, to its owner.
 */
@Service
public class OtpService {

    private static final String ALGORITHM = "HmacSHA256";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;          // the size recommended for GCM
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecretKeySpec encryptionKey;
    private final SecureRandom random = new SecureRandom();
    private final OtpCodeGenerator generator;

    public OtpService(OtpProperties properties, OtpCodeGenerator generator) {
        this.key = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), ALGORITHM);
        this.encryptionKey = new SecretKeySpec(properties.encryptionKeyBytes(), "AES");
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

    /** The value stored in otp_challenges.code_encrypted: Base64 of IV + encrypted code + tag. */
    public String encrypt(UUID transactionId, String code) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(CIPHER);   // not thread-safe: one per call
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(transactionId.toString().getBytes(StandardCharsets.US_ASCII));
            byte[] encrypted = cipher.doFinal(code.getBytes(StandardCharsets.US_ASCII));
            byte[] stored = new byte[IV_BYTES + encrypted.length];
            System.arraycopy(iv, 0, stored, 0, IV_BYTES);
            System.arraycopy(encrypted, 0, stored, IV_BYTES, encrypted.length);
            return Base64.getEncoder().encodeToString(stored);
        } catch (GeneralSecurityException e) {
            // AES-GCM is part of every Java runtime: this cannot happen with a 32-byte key
            throw new IllegalStateException("AES-GCM unavailable", e);
        }
    }

    /**
     * The code back, for its owner only. Empty when the value cannot be read: another key (the key was
     * changed), another payment, or a value modified in the database. The reason is never more precise.
     */
    public Optional<String> decrypt(UUID transactionId, String stored) {
        try {
            byte[] bytes = Base64.getDecoder().decode(stored);
            if (bytes.length <= IV_BYTES) {
                return Optional.empty();
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES));
            cipher.updateAAD(transactionId.toString().getBytes(StandardCharsets.US_ASCII));
            byte[] code = cipher.doFinal(bytes, IV_BYTES, bytes.length - IV_BYTES);
            return Optional.of(new String(code, StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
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
