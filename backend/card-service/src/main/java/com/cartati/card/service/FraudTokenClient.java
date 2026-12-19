package com.cartati.card.service;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.cartati.card.config.WalletProperties;
import com.cartati.card.exception.WalletRefusedException;

/**
 * Calls fraud-service, module token (P4 Safia): POST /api/tokens and POST /api/tokens/{token}/revoke.
 * The request carries the card number in clear: never log it, nor the deviceId. Timeouts: {@link WalletProperties}.
 */
@Component
public class FraudTokenClient implements TokenVault {

    private static final Logger log = LoggerFactory.getLogger(FraudTokenClient.class);

    private final RestClient fraud;
    private final WalletProperties properties;

    public FraudTokenClient(RestClient fraudRestClient, WalletProperties properties) {
        this.fraud = fraudRestClient;
        this.properties = properties;
    }

    @Override
    public CreatedToken create(UUID cardId, String pan, String deviceId) {
        try {
            TokenCreateResponse response = fraud.post().uri("/api/tokens")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new TokenCreateRequest(cardId, pan, properties.issuerId(), deviceId))
                    .retrieve()
                    .body(TokenCreateResponse.class);
            if (response == null || response.token() == null) {
                throw WalletRefusedException.tokenServiceUnavailable();
            }
            return new CreatedToken(response.token(), response.expiresAt());
        } catch (RestClientException e) {
            log.warn("Création de jeton refusée ou sans réponse cardId={}: {}", cardId, e.getClass().getSimpleName());
            throw WalletRefusedException.tokenServiceUnavailable();
        }
    }

    @Override
    public void revokeQuietly(String token) {
        try {
            fraud.post().uri("/api/tokens/{token}/revoke", token).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("Révocation du jeton non confirmée par fraud-service: {}", e.getClass().getSimpleName());
        }
    }

    /** Body of POST /api/tokens. toString hides the card number and the deviceId. */
    record TokenCreateRequest(UUID cardId, String pan, String issuerId, String deviceId) {
        @Override
        public String toString() {
            return "TokenCreateRequest[cardId=" + cardId + ", pan=****, issuerId=" + issuerId + ", deviceId=****]";
        }
    }

    record TokenCreateResponse(String token, Instant expiresAt) {
    }
}
