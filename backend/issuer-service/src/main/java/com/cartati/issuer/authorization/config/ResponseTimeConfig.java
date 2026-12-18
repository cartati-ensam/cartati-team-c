package com.cartati.issuer.authorization.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Turns on the cartati.response-time.* settings (CFL-89). */
@Configuration
@EnableConfigurationProperties(ResponseTimeProperties.class)
public class ResponseTimeConfig {
}
