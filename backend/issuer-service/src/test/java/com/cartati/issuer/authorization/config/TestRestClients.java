package com.cartati.issuer.authorization.config;

import org.springframework.web.client.RestClient;

/** For tests: the card-service RestClient with the real timeouts, but without Eureka. */
public final class TestRestClients {

    private TestRestClients() {
    }

    public static RestClient cardService(RestClient.Builder builder, CardServiceProperties properties) {
        return RestClientConfig.configure(builder, properties).build();
    }
}
