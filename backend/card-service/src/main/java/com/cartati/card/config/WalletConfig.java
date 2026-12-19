package com.cartati.card.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The HTTP client to fraud-service (CFL-133). Built from Spring's builder, so the trace id goes along. */
@Configuration
@EnableConfigurationProperties(WalletProperties.class)
public class WalletConfig {

    @Bean
    RestClient fraudRestClient(RestClient.Builder builder, WalletProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeoutMs());
        factory.setReadTimeout(properties.timeoutMs());
        return builder.baseUrl(properties.fraudUrl()).requestFactory(factory).build();
    }
}
