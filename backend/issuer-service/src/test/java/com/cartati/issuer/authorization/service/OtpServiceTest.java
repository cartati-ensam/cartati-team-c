package com.cartati.issuer.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.cartati.issuer.authorization.config.OtpProperties;
import com.cartati.issuer.authorization.domain.OtpChallenge;

/**
 * Drawing, hashing and checking a one-time code (CFL-81). Plain Java: no Spring, no database.
 */
class OtpServiceTest {

    private static final String SECRET = "test-only-secret-not-used-anywhere-else-0123456789";
    private static final String CODE = "048213";
    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");

    private final UUID transactionId = UUID.randomUUID();
    private final OtpService otp = service(SECRET, () -> CODE);

    // ── generate ────────────────────────────────────────────────────────────

    @Test
    void generate_gives_the_code_of_the_generator() {
        assertThat(otp.generate()).isEqualTo(CODE);
    }

    @Test
    void the_real_generator_always_gives_6_digits_and_varies() {
        SecureOtpCodeGenerator generator = new SecureOtpCodeGenerator();
        Set<String> seen = new HashSet<>();

        for (int i = 0; i < 1_000; i++) {
            String code = generator.next();
            assertThat(code).matches("^[0-9]{6}$");   // contract pattern, leading zeros kept
            seen.add(code);
        }
        // 1,000 draws among 1,000,000 codes: almost all different (not a fixed or tiny set)
        assertThat(seen).hasSizeGreaterThan(990);
    }

    // ── hash ────────────────────────────────────────────────────────────────

    @Test
    void the_hash_is_64_hexadecimal_characters_and_never_contains_the_code() {
        String hash = otp.hash(transactionId, CODE);

        assertThat(hash).matches("^[0-9a-f]{64}$").doesNotContain(CODE);
    }

    @Test
    void the_same_code_for_the_same_payment_always_gives_the_same_hash() {
        assertThat(otp.hash(transactionId, CODE)).isEqualTo(otp.hash(transactionId, CODE));
    }

    @Test
    void the_same_code_gives_another_hash_for_another_payment() {
        assertThat(otp.hash(transactionId, CODE)).isNotEqualTo(otp.hash(UUID.randomUUID(), CODE));
    }

    @Test
    void the_same_code_gives_another_hash_with_another_key() {
        OtpService otherKey = service("another-secret-key-with-more-than-32-chars", () -> CODE);

        // whoever steals the database but not the key cannot recompute the hashes
        assertThat(otherKey.hash(transactionId, CODE)).isNotEqualTo(otp.hash(transactionId, CODE));
    }

    // ── matches ─────────────────────────────────────────────────────────────

    @Test
    void the_right_code_matches() {
        assertThat(otp.matches(challengeFor(CODE), CODE)).isTrue();
    }

    @Test
    void a_wrong_code_does_not_match() {
        OtpChallenge challenge = challengeFor(CODE);

        assertThat(otp.matches(challenge, "048214")).isFalse();
        assertThat(otp.matches(challenge, "48213")).isFalse();     // the leading zero counts
        assertThat(otp.matches(challenge, "000000")).isFalse();
    }

    @Test
    void an_empty_code_does_not_match() {
        OtpChallenge challenge = challengeFor(CODE);

        assertThat(otp.matches(challenge, null)).isFalse();
        assertThat(otp.matches(challenge, "")).isFalse();
        assertThat(otp.matches(challenge, "   ")).isFalse();
    }

    @Test
    void the_right_code_of_another_payment_does_not_match() {
        // same code, but hashed for another transactionId
        OtpChallenge otherPayment = OtpChallenge.create(transactionId, otp.hash(UUID.randomUUID(), CODE),
                NOW.plusSeconds(300), NOW);

        assertThat(otp.matches(otherPayment, CODE)).isFalse();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private OtpChallenge challengeFor(String code) {
        return OtpChallenge.create(transactionId, otp.hash(transactionId, code), NOW.plusSeconds(300), NOW);
    }

    private static OtpService service(String secret, OtpCodeGenerator generator) {
        return new OtpService(new OtpProperties(secret, Duration.ofMinutes(5), 3), generator);
    }
}
