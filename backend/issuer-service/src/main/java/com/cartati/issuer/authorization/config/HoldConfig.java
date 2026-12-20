package com.cartati.issuer.authorization.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Turns on the cartati.issuer.hold-expiry setting (CFL-159). */
@Configuration
@EnableConfigurationProperties(HoldProperties.class)
public class HoldConfig {
}
