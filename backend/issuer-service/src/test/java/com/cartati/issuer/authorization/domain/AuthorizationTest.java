package com.cartati.issuer.authorization.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * The transitions of a payment waiting for its OTP (common.yaml: OTP_REQUIRED -> AUTORISEE | REFUSEE).
 * A final decision never changes.
 */
class AuthorizationTest {

    private static final Instant NOW = Instant.parse("2027-02-14T10:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(60);
    private static final String MASKED_PAN = "497010******1234";

    private final UUID accountId = UUID.randomUUID();

    @Test
    void a_payment_waiting_for_its_otp_has_no_account_and_no_decision_yet() {
        Authorization a = waitingForOtp();

        assertThat(a.getStatus()).isEqualTo(AuthorizationStatus.OTP_REQUIRED);
        assertThat(a.isOtpRequired()).isTrue();
        assertThat(a.getAccountId()).isNull();
        assertThat(a.getRefusalCode()).isNull();
        assertThat(a.getAuthorizationCode()).isNull();
    }

    @Test
    void the_right_code_approves_it() {
        Authorization a = waitingForOtp();

        a.approve(accountId, "K7Q2ZP", LATER);

        assertThat(a.getStatus()).isEqualTo(AuthorizationStatus.AUTORISEE);
        assertThat(a.getAccountId()).isEqualTo(accountId);
        assertThat(a.getAuthorizationCode()).isEqualTo("K7Q2ZP");
        assertThat(a.getUpdatedAt()).isEqualTo(LATER);
        assertThat(a.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void a_wrong_code_refuses_it() {
        Authorization a = waitingForOtp();

        a.refuse(null, RefusalCode.OTP_INVALIDE, LATER);

        assertThat(a.getStatus()).isEqualTo(AuthorizationStatus.REFUSEE);
        assertThat(a.getRefusalCode()).isEqualTo(RefusalCode.OTP_INVALIDE);
        assertThat(a.getUpdatedAt()).isEqualTo(LATER);
    }

    @Test
    void an_approved_payment_can_never_be_refused_or_approved_again() {
        Authorization a = waitingForOtp();
        a.approve(accountId, "K7Q2ZP", LATER);

        assertThatThrownBy(() -> a.refuse(null, RefusalCode.OTP_INVALIDE, LATER))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> a.approve(accountId, "AAAAAA", LATER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(a.getAuthorizationCode()).isEqualTo("K7Q2ZP");
    }

    @Test
    void a_payment_decided_without_otp_cannot_go_through_the_otp_transitions() {
        Authorization refused = Authorization.refused(UUID.randomUUID(), null, null, 100L, "MAD", "M-001",
                null, RefusalCode.CARTE_BLOQUEE, NOW);

        assertThatThrownBy(() -> refused.approve(accountId, "K7Q2ZP", LATER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(refused.getStatus()).isEqualTo(AuthorizationStatus.REFUSEE);
    }

    private static Authorization waitingForOtp() {
        return Authorization.otpRequired(UUID.randomUUID(), UUID.randomUUID(), 20_000L, "MAD", "M-001",
                MASKED_PAN, NOW);
    }
}
