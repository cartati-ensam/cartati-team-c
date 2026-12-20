package com.cartati.card.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * issuer-service, called to close a prepaid account (CFL-123, contract issuer-service.provides-to.card-service),
 * under {@code cartati.card.issuer} in application.yml.
 *
 * @param url       base URL of issuer-service
 * @param timeoutMs connect and read timeout: the contract gives 2000 ms, then card-service answers 503
 */
@Validated
@ConfigurationProperties(prefix = "cartati.card.issuer")
public record IssuerProperties(@NotBlank String url, @Positive int timeoutMs) {
}
