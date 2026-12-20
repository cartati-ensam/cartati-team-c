package com.cartati.issuer.authorization.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/** CFL-159: cartati.issuer.hold-expiry, 7 days unless ISSUER_HOLD_EXPIRY says otherwise. */
class HoldPropertiesTest {

    @Test
    void a_reservation_is_kept_7_days_by_default_and_5_minutes_for_the_demo() throws Exception {
        assertThat(productionWith(Map.of())).isEqualTo(Duration.ofDays(7));
        assertThat(productionWith(Map.of("ISSUER_HOLD_EXPIRY", "5m"))).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void no_delay_would_release_every_payment_at_once_so_it_is_refused() {
        assertThatThrownBy(() -> new HoldProperties(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HoldProperties(Duration.ofDays(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    /** The real application.yml, read like Spring does, with these environment variables. */
    private static Duration productionWith(Map<String, Object> variables) throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        environment.getPropertySources().addLast(new YamlPropertySourceLoader()
                .load("main", new FileSystemResource("src/main/resources/application.yml")).get(0));
        String value = environment.getProperty("cartati.issuer.hold-expiry");
        return new Binder(new MapConfigurationPropertySource(Map.of("cartati.issuer.hold-expiry", value)))
                .bind("cartati.issuer", HoldProperties.class).get().holdExpiry();
    }
}
