package com.cartati.issuer.authorization.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.cloud.client.loadbalancer.LoadBalancerRequestFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * The HTTP client used to call card-service: Eureka name + short timeouts.
 *
 * The load-balancer interceptor is built here, not injected: when spring-retry is on the classpath
 * (it comes with RabbitMQ, CFL-157), Spring Cloud replaces its LoadBalancerInterceptor bean with a
 * RetryLoadBalancerInterceptor. The live card check must NOT be retried (2 s budget, the switch retries
 * anyway), so the plain interceptor is always used.
 */
@Configuration
@EnableConfigurationProperties(CardServiceProperties.class)
public class RestClientConfig {

    @Bean
    public RestClient cardServiceRestClient(RestClient.Builder builder, CardServiceProperties properties,
                                            ObjectProvider<LoadBalancerClient> loadBalancer,
                                            ObjectProvider<LoadBalancerRequestFactory> requests) {
        if (properties.loadBalanced()) {
            // turns http://card-service into the real address found in Eureka, without any retry
            builder.requestInterceptor(new LoadBalancerInterceptor(loadBalancer.getObject(), requests.getObject()));
        }
        return configure(builder, properties).build();
    }

    /** Base url and timeouts. Also used by the tests, without Eureka. */
    static RestClient.Builder configure(RestClient.Builder builder, CardServiceProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        return builder.baseUrl(properties.url()).requestFactory(requestFactory);
    }
}
