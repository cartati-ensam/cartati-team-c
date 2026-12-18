package com.cartati.issuer.reconciliation.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How to reach switch-service to download the clearing file (keys cartati.switch-service.* of application.yml).
 *
 * @param url            base address. "http://switch-service" = the name registered in Eureka
 * @param connectTimeout max time to open the connection
 * @param readTimeout    max silence while reading the file. Long on purpose: an evening batch, nobody is waiting
 * @param loadBalanced   true: the url is a Eureka name. false: a real address (tests)
 */
@ConfigurationProperties(prefix = "cartati.switch-service")
public record SwitchServiceProperties(
        @DefaultValue("http://switch-service") String url,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("30s") Duration readTimeout,
        @DefaultValue("true") boolean loadBalanced) {
}
