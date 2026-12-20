package com.cartati.card.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The HTTP client to issuer-service (CFL-123). Built from Spring's builder, so the trace id goes along. */
@Configuration
@EnableConfigurationProperties(IssuerProperties.class)
public class IssuerConfig {

    @Bean
    RestClient issuerRestClient(RestClient.Builder builder, IssuerProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeoutMs());
        factory.setReadTimeout(properties.timeoutMs());
        return builder.baseUrl(properties.url()).requestFactory(factory).build();
    }
}
