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

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OtpConfig.class);

    @Test
    void the_values_of_application_yml_are_read() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET,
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
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET)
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
        runner.withPropertyValues("cartati.otp.secret=${OTP_HMAC_SECRET}")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void a_key_shorter_than_32_characters_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=too-short-0123456789")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void more_than_3_attempts_is_refused_because_the_database_stops_at_3() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.max-attempts=4")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void zero_attempts_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.max-attempts=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void a_zero_validity_is_refused() {
        runner.withPropertyValues("cartati.otp.secret=" + GOOD_SECRET, "cartati.otp.ttl=0s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void the_key_never_appears_in_the_text_of_the_settings() {
        OtpProperties otp = new OtpProperties(GOOD_SECRET, Duration.ofMinutes(5), 3);

        assertThat(otp.toString()).doesNotContain(GOOD_SECRET).contains("secret=***");
    }
}
