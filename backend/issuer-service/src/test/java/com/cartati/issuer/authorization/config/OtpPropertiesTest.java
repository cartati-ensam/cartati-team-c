package com.cartati.issuer.authorization.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The cartati.otp.* settings, checked at startup (CFL-81). Only OtpConfig is started:
 * no database, no web server, so each case takes milliseconds.
 */
class OtpPropertiesTest {

    private static final String GOOD_SECRET = "a-good-secret-with-at-least-32-characters";
    /** 32 bytes in Base64: "test-only-key-not-used-anywhere!". */
    private static final String GOOD_KEY = "dGVzdC1vbmx5LWtleS1ub3QtdXNlZC1hbnl3aGVyZSE=";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OtpConfig.class);

    @Test
    void the_values_of_application_yml_are_read() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY,
                        "cartati.otp.ttl=5m", "cartati.otp.max-attempts=3")
                .run(context -> {
                    OtpProperties otp = context.getBean(OtpProperties.class);
                    assertThat(otp.secret()).isEqualTo(GOOD_SECRET);
                    assertThat(otp.ttl()).isEqualTo(Duration.ofMinutes(5));
                    assertThat(otp.maxAttempts()).isEqualTo(3);
                });
    }

    @Test
    void without_ttl_and_attempts_the_defaults_are_5_minutes_and_3_attempts() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY)
                .run(context -> {
                    OtpProperties otp = context.getBean(OtpProperties.class);
                    assertThat(otp.ttl()).isEqualTo(Duration.ofMinutes(5));
                    assertThat(otp.maxAttempts()).isEqualTo(3);
                });
    }

    @Test
    void the_service_does_not_start_without_the_key() {
        runner.run(context -> assertThat(context).hasFailed());
    }

    @Test
    void the_service_does_not_start_when_the_environment_variable_is_missing() {
        // exactly what application.yml says; OTP_HMAC_SECRET is not set in the tests
        runner.withPropertyValues("cartati.otp.secret=${OTP_HMAC_SECRET}", "cartati.otp.encryption-key=" + GOOD_KEY)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void a_key_shorter_than_32_characters_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=too-short-0123456789", "cartati.otp.encryption-key=" + GOOD_KEY)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void more_than_3_attempts_is_refused_because_the_database_stops_at_3() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY, "cartati.otp.max-attempts=4")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void zero_attempts_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY, "cartati.otp.max-attempts=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void a_zero_validity_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY, "cartati.otp.ttl=0s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void the_keys_never_appear_in_the_text_of_the_settings() {
        OtpProperties otp = new OtpProperties(GOOD_SECRET, GOOD_KEY, Duration.ofMinutes(5), 3);

        assertThat(otp.toString()).doesNotContain(GOOD_SECRET).doesNotContain(GOOD_KEY)
                .contains("secret=***").contains("encryptionKey=***");
    }

    // ── the encryption key of CFL-84 ────────────────────────────────────────

    @Test
    void the_encryption_key_is_read_as_32_bytes() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + GOOD_KEY)
                .run(context -> assertThat(context.getBean(OtpProperties.class).encryptionKeyBytes()).hasSize(32));
    }

    @Test
    void the_service_does_not_start_without_the_encryption_key() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void the_service_does_not_start_when_its_environment_variable_is_missing() {
        // exactly what application.yml says; OTP_ENCRYPTION_KEY is not set in the tests
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET,
                        "cartati.otp.encryption-key=${OTP_ENCRYPTION_KEY}")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void an_encryption_key_that_is_not_base64_is_refused_without_being_printed() {
        String notBase64 = "this is not base64 at all !!";
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + notBase64)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(fullMessage(context.getStartupFailure())).doesNotContain(notBase64);
                });
    }

    @Test
    void an_encryption_key_of_16_bytes_is_refused() {
        String sixteenBytes = "MDEyMzQ1Njc4OWFiY2RlZg==";   // AES-128: too weak for this project
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.encryption-key=" + sixteenBytes)
                .run(context -> assertThat(context).hasFailed());
    }

    private static String fullMessage(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (Throwable e = error; e != null; e = e.getCause()) {
            text.append(e.getMessage()).append('\n');
        }
        return text.toString();
    }
}
