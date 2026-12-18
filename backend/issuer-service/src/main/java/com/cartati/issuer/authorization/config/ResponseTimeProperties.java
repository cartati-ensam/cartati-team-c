package com.cartati.issuer.authorization.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The issuer answers an authorization in under 2 s (ADR-0002, CFL-89): the switch gives up after 3 s.
 * Keys cartati.response-time.* of application.yml.
 *
 * @param budget      a slower answer is written in the logs (WARN). Nothing is cut here: the limits do it
 * @param lockTimeout max wait for a row locked by another payment, then the payment is refused.
 *                    Never 0: for PostgreSQL it means "wait for ever"
 */
@ConfigurationProperties(prefix = "cartati.response-time")
public record ResponseTimeProperties(
        @DefaultValue("2s") Duration budget,
        @DefaultValue("500ms") Duration lockTimeout) {

    public ResponseTimeProperties {
        if (lockTimeout.toMillis() < 1) {
            throw new IllegalArgumentException("cartati.response-time.lock-timeout must be at least 1 ms");
        }
    }
}
