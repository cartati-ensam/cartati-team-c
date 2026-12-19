package com.cartati.issuer.authorization.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.cartati.issuer.authorization.dto.CardVerificationRequest;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;

/**
 * The live card check: POST /internal/v1/cards/verify on card-service (contracts/issuer-card.yaml).
 *
 * Either card-service answers with a result (OK, BLOCKED, CVV_MISMATCH...), or this client throws
 * {@link CardServiceUnavailableException}: timeout (500 ms), connection refused, HTTP error,
 * unreadable body or missing result. No retry: the 2 s budget is too short, and the switch retries anyway.
 *
 * The request body holds the PAN and the CVV: it is never logged. Logs carry the result, the cardId
 * and the duration; the transactionId is already in every log line (MDC).
 */
@Component
public class CardServiceClient {

    static final String VERIFY_PATH = "/internal/v1/cards/verify";

    private static final Logger log = LoggerFactory.getLogger(CardServiceClient.class);

    private final RestClient restClient;

    public CardServiceClient(@Qualifier("cardServiceRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public CardVerificationResponse verify(CardVerificationRequest request) {
        long start = System.nanoTime();
        CardVerificationResponse response;
        try {
            response = restClient.post()
                    .uri(VERIFY_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(CardVerificationResponse.class);
        } catch (RestClientException | IllegalStateException e) {
            // IllegalStateException: the load balancer found no card-service in Eureka (both just started, or it is down)
            // only the kind of failure: an exception message could quote the request
            log.warn("Vérification de carte impossible ({}) après {} ms", e.getClass().getSimpleName(), elapsedMs(start));
            throw new CardServiceUnavailableException(e.getClass().getSimpleName());
        }
        if (response == null || response.result() == null) {
            log.warn("Vérification de carte sans résultat après {} ms", elapsedMs(start));
            throw new CardServiceUnavailableException("réponse sans result");
        }
        log.info("Vérification de carte : result={} cardId={} en {} ms",
                response.result(), response.cardId(), elapsedMs(start));
        return response;
    }

    private static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
