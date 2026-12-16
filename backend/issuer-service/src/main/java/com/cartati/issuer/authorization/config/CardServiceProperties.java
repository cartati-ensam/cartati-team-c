package com.cartati.issuer.authorization.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How to reach card-service for the live card check (keys cartati.card-service.* of application.yml).
 *
 * @param url            base address. "http://card-service" = the name registered in Eureka (lb://card-service)
 * @param connectTimeout max time to open the connection
 * @param readTimeout    max time to wait for the answer: 500 ms (contracts/issuer-card.yaml,
 *                       x-card-check-response-budget-ms), inside the issuer's own 2 s budget
 * @param loadBalanced   true: the url is a Eureka name. false: a real address (tests)
 */
@ConfigurationProperties(prefix = "cartati.card-service")
public record CardServiceProperties(
        @DefaultValue("http://card-service") String url,
        @DefaultValue("200ms") Duration connectTimeout,
        @DefaultValue("500ms") Duration readTimeout,
        @DefaultValue("true") boolean loadBalanced) {
}
