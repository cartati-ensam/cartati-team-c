package com.cartati.issuer.authorization.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * The rules of a one-time code that need no database: when it expires and how many
 * attempts are left. The clock is passed in, so "6 minutes later" needs no waiting.
 */
class OtpChallengeTest {

    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");
    private static final Instant EXPIRES_AT = NOW.plusSeconds(300);   // 5 minutes

    private final OtpChallenge challenge = OtpChallenge.create(UUID.randomUUID(), "hash", EXPIRES_AT, NOW);

    @Test
    void a_new_challenge_has_no_attempt() {
        assertThat(challenge.getAttempts()).isZero();
        assertThat(challenge.attemptsLeft(3)).isEqualTo(3);
        assertThat(challenge.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void the_code_is_valid_until_the_last_second() {
        assertThat(challenge.isExpired(NOW)).isFalse();
        assertThat(challenge.isExpired(EXPIRES_AT.minusSeconds(1))).isFalse();
    }

    @Test
    void the_code_is_expired_at_the_limit_and_after() {
        assertThat(challenge.isExpired(EXPIRES_AT)).isTrue();
        assertThat(challenge.isExpired(NOW.plusSeconds(360))).isTrue();   // 6 minutes later
    }

    @Test
    void each_wrong_code_uses_one_attempt_and_the_count_never_goes_below_zero() {
        challenge.recordFailedAttempt();
        assertThat(challenge.attemptsLeft(3)).isEqualTo(2);

        challenge.recordFailedAttempt();
        challenge.recordFailedAttempt();
        assertThat(challenge.getAttempts()).isEqualTo(3);
        assertThat(challenge.attemptsLeft(3)).isZero();
        assertThat(challenge.attemptsLeft(2)).isZero();
    }

    @Test
    void the_text_of_a_challenge_never_shows_the_hash() {
        OtpChallenge withRealLookingHash = OtpChallenge.create(UUID.randomUUID(), "9f86d081884c7d65", EXPIRES_AT, NOW);

        assertThat(withRealLookingHash.toString()).doesNotContain("9f86d081884c7d65").contains("attempts=0");
    }
}
