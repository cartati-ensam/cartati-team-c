package com.cartati.issuer.reconciliation.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.cloud.client.loadbalancer.LoadBalancerRequestFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * The HTTP client used to download the clearing file: Eureka name + timeouts + the token asked by switch-service.
 * Like the card-service client of the authorization module, it uses the plain load-balancer interceptor:
 * the retries are done in one place only, the RabbitMQ listener.
 */
@Configuration
@EnableConfigurationProperties(SwitchServiceProperties.class)
public class SwitchServiceClientConfig {

    @Bean
    public RestClient switchServiceRestClient(RestClient.Builder builder, SwitchServiceProperties properties,
                                              ObjectProvider<LoadBalancerClient> loadBalancer,
                                              ObjectProvider<LoadBalancerRequestFactory> requests) {
        if (properties.loadBalanced()) {
            builder.requestInterceptor(new LoadBalancerInterceptor(loadBalancer.getObject(), requests.getObject()));
        }
        return configure(builder, properties).build();
    }

    /** Base url, timeouts and token. Also used by the tests, without Eureka. */
    public static RestClient.Builder configure(RestClient.Builder builder, SwitchServiceProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        return builder.baseUrl(properties.url()).requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken().strip());
    }
}
