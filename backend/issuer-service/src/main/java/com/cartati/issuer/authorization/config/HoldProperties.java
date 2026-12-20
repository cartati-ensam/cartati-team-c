package com.cartati.issuer.authorization.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How long the money of an approved payment stays reserved (CFL-159). Keys cartati.issuer.* of application.yml.
 *
 * @param holdExpiry a payment not captured after this time gives its money back. Longer than the time between a
 *                   capture and its clearing file, otherwise a captured payment would be released before it is paid
 */
@ConfigurationProperties(prefix = "cartati.issuer")
public record HoldProperties(@DefaultValue("7d") Duration holdExpiry) {

    public HoldProperties {
        if (!holdExpiry.isPositive()) {
            throw new IllegalArgumentException("cartati.issuer.hold-expiry must be positive");
        }
    }
}
