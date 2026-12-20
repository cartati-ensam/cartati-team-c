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
 * @param accessToken    secret shared with switch-service, which answers 401 without it. Read from the environment
 *                       variable CLEARING_ACCESS_TOKEN, never written in the code. 32 characters minimum
 */
@ConfigurationProperties(prefix = "cartati.switch-service")
public record SwitchServiceProperties(
        @DefaultValue("http://switch-service") String url,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("30s") Duration readTimeout,
        @DefaultValue("true") boolean loadBalanced,
        String accessToken) {

    private static final int MIN_TOKEN_LENGTH = 32;

    /** Stops the service at startup, without printing the value: no token = no file, and no payment ever settled. */
    public SwitchServiceProperties {
        if (accessToken == null || accessToken.strip().length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException("cartati.switch-service.access-token (CLEARING_ACCESS_TOKEN) must have "
                    + MIN_TOKEN_LENGTH + " characters or more");
        }
    }

    /** Never the token: these properties may end up in a log or an error message. */
    @Override
    public String toString() {
        return "SwitchServiceProperties[url=" + url + ", connectTimeout=" + connectTimeout + ", readTimeout="
                + readTimeout + ", loadBalanced=" + loadBalanced + ", accessToken=***]";
    }
}
