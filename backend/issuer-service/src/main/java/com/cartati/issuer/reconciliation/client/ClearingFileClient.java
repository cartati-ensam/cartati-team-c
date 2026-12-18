package com.cartati.issuer.reconciliation.client;

import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.cartati.issuer.reconciliation.exception.ClearingFileUnavailableException;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;

/**
 * Downloads the clearing file from switch-service: GET /api/clearing/files/{date} (CFL-116).
 *
 * Returns the raw bytes, never a String nor an object: the SHA-256 of the event is the one of the exact
 * bytes, so nothing may decode them before ClearingFileReader has checked it.
 * No retry here: the RabbitMQ listener does it.
 */
@Component
public class ClearingFileClient {

    /** The downloadPath allowed by clearing.file.ready.schema.json: a message cannot make us call anything else. */
    private static final Pattern DOWNLOAD_PATH = Pattern.compile("/api/clearing/files/[0-9]{4}-[0-9]{2}-[0-9]{2}");

    private static final Logger log = LoggerFactory.getLogger(ClearingFileClient.class);

    private final RestClient restClient;

    public ClearingFileClient(@Qualifier("switchServiceRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    /**
     * @param downloadPath the one of the event
     * @throws InvalidClearingFileException     the path breaks the contract: trying again is useless
     * @throws ClearingFileUnavailableException no file this time: trying again can work
     */
    public byte[] download(String downloadPath) {
        if (downloadPath == null || !DOWNLOAD_PATH.matcher(downloadPath).matches()) {
            throw new InvalidClearingFileException("downloadPath does not follow the contract");
        }
        byte[] content;
        try {
            content = restClient.get()
                    .uri(downloadPath)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(byte[].class);
        } catch (RestClientResponseException e) {
            throw unavailable(downloadPath, "HTTP " + e.getStatusCode().value());
        } catch (RestClientException | IllegalStateException e) {
            // IllegalStateException: the load balancer found no switch-service in Eureka
            throw unavailable(downloadPath, e.getClass().getSimpleName());
        }
        if (content == null || content.length == 0) {
            throw unavailable(downloadPath, "empty answer");
        }
        log.info("Fichier de compensation téléchargé : {} ({} octets)", downloadPath, content.length);
        return content;
    }

    private static ClearingFileUnavailableException unavailable(String downloadPath, String reason) {
        log.warn("Fichier de compensation indisponible : {} ({})", downloadPath, reason);
        return new ClearingFileUnavailableException(reason);
    }
}
