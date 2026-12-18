package com.cartati.issuer.authorization.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

class ResponseTimePropertiesTest {

    @Test
    void no_lock_timeout_would_mean_waiting_for_ever_so_it_is_refused() {
        assertThatThrownBy(() -> new ResponseTimeProperties(Duration.ofSeconds(2), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** The tests run with longer waits: check here what production really uses. */
    @Test
    void production_waits_at_most_500_ms_for_a_lock_or_a_connection() throws Exception {
        PropertySource<?> yml = new YamlPropertySourceLoader()
                .load("main", new FileSystemResource("src/main/resources/application.yml")).get(0);

        assertThat(yml.getProperty("cartati.response-time.lock-timeout")).hasToString("500ms");
        assertThat(yml.getProperty("cartati.response-time.budget")).hasToString("2s");
        assertThat(yml.getProperty("spring.datasource.hikari.connection-timeout")).hasToString("500");
    }
}
