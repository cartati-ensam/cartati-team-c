package com.cartati.card.service;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.cartati.card.exception.PrepaidClosureRefusedException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Calls issuer-service, module authorization (P5 Btissam): POST /internal/v1/accounts/{accountId}/close
 * (contract issuer-service.provides-to.card-service, CFL-123). Timeout: {@link com.cartati.card.config.IssuerProperties}.
 *
 * <p>Answers of the issuer, for the agent: 200 → the payout; 409 HOLD_PENDING → 409; 400, 404, 422 → the same
 * status with the issuer's code; no answer in time, or 5xx → 503 ISSUER_UNAVAILABLE.
 */
@Component
public class IssuerAccountClient implements IssuerAccounts {

    private static final Logger log = LoggerFactory.getLogger(IssuerAccountClient.class);

    private final RestClient issuer;
    private final ObjectMapper json;

    public IssuerAccountClient(RestClient issuerRestClient, ObjectMapper json) {
        this.issuer = issuerRestClient;
        this.json = json;
    }

    @Override
    public Payout closeAccount(UUID accountId, UUID cardId, UUID targetAccountId) {
        try {
            Payout payout = issuer.post().uri("/internal/v1/accounts/{accountId}/close", accountId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CloseAccountRequest(cardId, targetAccountId))
                    .retrieve()
                    .body(Payout.class);
            if (payout == null) {
                throw PrepaidClosureRefusedException.issuerUnavailable();
            }
            return payout;
        } catch (RestClientResponseException e) {
            HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
            String code = problemCode(e);
            log.warn("Clôture du compte prépayé refusée par l'émetteur cardId={} status={} code={}",
                    cardId, e.getStatusCode().value(), code);
            if (status == HttpStatus.CONFLICT) {
                throw PrepaidClosureRefusedException.holdPending();
            }
            if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.NOT_FOUND
                    || status == HttpStatus.UNPROCESSABLE_ENTITY) {
                throw PrepaidClosureRefusedException.refusedByIssuer(status, code);
            }
            throw PrepaidClosureRefusedException.issuerUnavailable();
        } catch (RestClientException e) {
            log.warn("Clôture du compte prépayé sans réponse de l'émetteur cardId={}: {}",
                    cardId, e.getClass().getSimpleName());
            throw PrepaidClosureRefusedException.issuerUnavailable();
        }
    }

    /** The "code" of the issuer's problem+json, if it has one. */
    private String problemCode(RestClientResponseException e) {
        try {
            JsonNode body = json.readTree(e.getResponseBodyAsString());
            return body != null && body.hasNonNull("code") ? body.get("code").asText() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** CloseAccountRequest of the contract. targetAccountId absent (null) → cash at the counter. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CloseAccountRequest(UUID cardId, UUID targetAccountId) {
    }
}
