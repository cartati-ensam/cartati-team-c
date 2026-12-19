package com.cartati.card.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Mobile wallet (CFL-133): where the token module of fraud-service is (P4 Safia, contract
 * fraud-service.provides-to.card-service.yaml) and how long card-service waits for it.
 *
 * @param fraudUrl  base URL of fraud-service, e.g. http://fraud-service:8089 in the compose file
 * @param issuerId  our bank's id in the token vault (one bank only)
 * @param timeoutMs connect and read timeout; the contract gives create and revoke 1000 ms
 */
@ConfigurationProperties(prefix = "cartati.card.wallet")
public record WalletProperties(String fraudUrl, String issuerId, int timeoutMs) {
}
