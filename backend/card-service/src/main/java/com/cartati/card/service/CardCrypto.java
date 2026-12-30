package com.cartati.card.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.stream.IntStream;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

import com.cartati.card.config.CardProperties;

/**
 * The only class that touches card secrets.
 * <ul>
 *   <li>The card number is stored encrypted with AES-256-GCM: [12-byte IV][ciphertext + tag].</li>
 *   <li>pan_hash = HMAC-SHA256(key, "PAN|" + pan): finds a card from its number without decrypting.
 *       A plain SHA-256 would be broken by brute force, since a card number has few unknown digits.</li>
 *   <li>cvv_hmac = HMAC-SHA256(key, "CVV|" + pan + "|" + cvv): the CVV is bound to its card.
 *       Whoever steals the database alone learns nothing: the key is outside it. The issuer's live card-check uses the same formula.</li>
 *   <li>CFL-167: the CVV itself is DERIVED, never stored, as a real issuer does: 3 digits computed with the
 *       secret key from the number and the expiry ({@link #derivedCvv}). card-service can compute it again to
 *       show it to the holder; without the key nobody can.</li>
 *   <li>A card issued before CFL-167 has a random CVV: {@link #cvvOf} finds it again from cvv_hmac, with the key.</li>
 * </ul>
 * Never log the values that go in or out of this class.
 */
@Component
public class CardCrypto {

    private static final String AES = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec aesKey;
    private final SecretKeySpec hmacKey;
    private final SecureRandom random = new SecureRandom();

    public CardCrypto(CardProperties properties) {
        byte[] aes = decode(properties.panEncryptionKey(), "CARD_PAN_KEY");
        byte[] hmac = decode(properties.hmacKey(), "CARD_HMAC_KEY");
        if (aes.length != 32) {
            throw new IllegalStateException("CARD_PAN_KEY must be 32 bytes (AES-256), got " + aes.length);
        }
        if (hmac.length < 32) {
            throw new IllegalStateException("CARD_HMAC_KEY must be at least 32 bytes, got " + hmac.length);
        }
        this.aesKey = new SecretKeySpec(aes, "AES");
        this.hmacKey = new SecretKeySpec(hmac, "HmacSHA256");
    }

    public byte[] encryptPan(String pan) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AES);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(pan.getBytes(StandardCharsets.US_ASCII));
            return ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("card number encryption failed", e);
        }
    }

    public String decryptPan(byte[] stored) {
        try {
            Cipher cipher = Cipher.getInstance(AES);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES));
            byte[] pan = cipher.doFinal(stored, IV_BYTES, stored.length - IV_BYTES);
            return new String(pan, StandardCharsets.US_ASCII);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("card number decryption failed", e);
        }
    }

    public String panHash(String pan) {
        return hmacHex("PAN|" + pan);
    }

    /**
     * CFL-167: the CVV of a card, computed from its number and expiry with the HMAC key: HMAC-SHA256(key,
     * "CVV-DERIVE|" + pan + "|" + MM + YYYY), first 8 bytes as a number, modulo 1000, on 3 digits. The same card
     * always gives the same CVV, so it never needs to be stored.
     */
    public String derivedCvv(String pan, int expiryMonth, int expiryYear) {
        byte[] mac = hmac("CVV-DERIVE|" + pan + "|" + String.format("%02d%04d", expiryMonth, expiryYear));
        long value = ByteBuffer.wrap(mac, 0, Long.BYTES).getLong();
        return String.format("%03d", Math.floorMod(value, 1000L));
    }

    /**
     * The CVV of a card, whatever its age, without changing anything: the derived one, or for a card issued before
     * CFL-167 (random CVV) the only one of the 1000 possible values whose HMAC is the stored one. Takes a few
     * milliseconds at most, and needs the HMAC key. Empty only if cvv_hmac was made with another key.
     */
    public Optional<String> cvvOf(String pan, int expiryMonth, int expiryYear, String storedCvvHmac) {
        String derived = derivedCvv(pan, expiryMonth, expiryYear);
        if (cvvMatches(pan, derived, storedCvvHmac)) {
            return Optional.of(derived);
        }
        return IntStream.range(0, 1000)
                .mapToObj(value -> String.format("%03d", value))
                .filter(cvv -> cvvMatches(pan, cvv, storedCvvHmac))
                .findFirst();
    }

    public String cvvHmac(String pan, String cvv) {
        return hmacHex("CVV|" + pan + "|" + cvv);
    }

    /**
     * True when {@code cvv} is the CVV of card {@code pan}. Constant-time comparison, so the answer time
     * gives no hint about how many characters matched.
     */
    public boolean cvvMatches(String pan, String cvv, String storedCvvHmac) {
        byte[] computed = cvvHmac(pan, cvv).getBytes(StandardCharsets.US_ASCII);
        byte[] stored = storedCvvHmac.getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(computed, stored);
    }

    private String hmacHex(String value) {
        return HexFormat.of().formatHex(hmac(value));
    }

    private byte[] hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            return mac.doFinal(value.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC failed", e);
        }
    }

    private static byte[] decode(String base64, String name) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(name + " is not valid Base64");
        }
    }
}
