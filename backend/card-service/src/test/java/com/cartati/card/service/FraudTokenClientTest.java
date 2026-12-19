package com.cartati.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.cartati.card.config.WalletProperties;
import com.cartati.card.exception.WalletRefusedException;

/** The calls to fraud-service, module token (CFL-133), as the contract fraud-service.provides-to.card-service says. */
class FraudTokenClientTest {

    private static final String FRAUD = "http://fraud-service:8089";
    private MockRestServiceServer server;
    private FraudTokenClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(FRAUD);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new FraudTokenClient(builder.build(), new WalletProperties(FRAUD, "CARTATI", 1000));
    }

    @Test
    void create_sends_the_card_the_number_our_issuer_id_and_the_device() {
        UUID cardId = UUID.fromString("7f0c1f6e-2a7b-4c1d-9e3f-0a1b2c3d4e5f");
        server.expect(requestTo(FRAUD + "/api/tokens")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"cardId":"7f0c1f6e-2a7b-4c1d-9e3f-0a1b2c3d4e5f","pan":"4970101234567897",
                         "issuerId":"CARTATI","deviceId":"device-secret"}"""))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"token\":\"tok-1\",\"expiresAt\":\"2027-12-19T10:00:00Z\"}"));

        TokenVault.CreatedToken token = client.create(cardId, "4970101234567897", "device-secret");

        assertThat(token.token()).isEqualTo("tok-1");
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2027-12-19T10:00:00Z"));
        server.verify();
    }

    @Test
    void an_error_of_the_token_module_becomes_503_token_service_unavailable() {
        server.expect(requestTo(FRAUD + "/api/tokens")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.create(UUID.randomUUID(), "4970101234567897", "device-secret"))
                .isInstanceOf(WalletRefusedException.class)
                .hasMessageNotContaining("4970101234567897")
                .extracting("code").isEqualTo("TOKEN_SERVICE_UNAVAILABLE");
    }

    @Test
    void revoke_calls_the_revoke_endpoint_and_never_throws() {
        server.expect(requestTo(FRAUD + "/api/tokens/tok-1/revoke")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(requestTo(FRAUD + "/api/tokens/tok-2/revoke")).andRespond(withServerError());

        client.revokeQuietly("tok-1");
        assertThatCode(() -> client.revokeQuietly("tok-2")).doesNotThrowAnyException();
        server.verify();
    }

    @Test
    void the_request_never_prints_the_card_number() {
        assertThat(new FraudTokenClient.TokenCreateRequest(UUID.randomUUID(), "4970101234567897", "CARTATI", "secret")
                .toString()).doesNotContain("4970101234567897").doesNotContain("secret");
    }
}
