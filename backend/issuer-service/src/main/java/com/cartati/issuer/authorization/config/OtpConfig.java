package com.cartati.issuer.authorization.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Turns on the cartati.otp.* settings (CFL-81). */
@Configuration
@EnableConfigurationProperties(OtpProperties.class)
public class OtpConfig {
}
