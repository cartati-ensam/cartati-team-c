package com.cartati.issuer.reconciliation.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The token of the clearing file: required at startup, never printed. */
class SwitchServicePropertiesTest {

    private static final String GOOD_TOKEN = "0123456789abcdef0123456789abcdef";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OnlyTheProperties.class);

    @Test
    void the_token_is_read_and_never_printed() {
        runner.withPropertyValues("cartati.switch-service.access-token=" + GOOD_TOKEN).run(context -> {
            SwitchServiceProperties properties = context.getBean(SwitchServiceProperties.class);
            assertThat(properties.accessToken()).isEqualTo(GOOD_TOKEN);
            assertThat(properties.toString()).doesNotContain(GOOD_TOKEN);
        });
    }

    @Test
    void the_service_does_not_start_without_the_token() {
        runner.run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "too-short-0123456789",
            "${CLEARING_ACCESS_TOKEN}"})   // what application.yml says; the variable is not set in the tests
    void a_missing_or_short_token_stops_the_service_without_being_printed(String token) {
        runner.withPropertyValues("cartati.switch-service.access-token=" + token).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("CLEARING_ACCESS_TOKEN").hasMessageNotContaining("too-short");
        });
    }

    @EnableConfigurationProperties(SwitchServiceProperties.class)
    static class OnlyTheProperties {
    }
}
