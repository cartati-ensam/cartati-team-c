package com.cartati.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.cartati.card.exception.PrepaidClosureRefusedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/** The call to issuer-service closeAccount (CFL-123), as the contract issuer-service.provides-to.card-service says. */
class IssuerAccountClientTest {

    private static final String ISSUER = "http://issuer-service:8087";
    private static final UUID ACCOUNT = UUID.fromString("a1b2c3d4-0000-4000-8000-000000000001");
    private static final UUID CARD = UUID.fromString("c1b2c3d4-0000-4000-8000-000000000002");
    private static final UUID CURRENT = UUID.fromString("d1b2c3d4-0000-4000-8000-000000000003");
    private static final String URL = ISSUER + "/internal/v1/accounts/" + ACCOUNT + "/close";

    private MockRestServiceServer server;
    private IssuerAccountClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(ISSUER);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new IssuerAccountClient(builder.build(), new ObjectMapper().registerModule(new JavaTimeModule()));
    }

    @Test
    void cash_payout_sends_the_card_only_and_reads_the_payout() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"cardId\":\"" + CARD + "\"}", true))
                .andRespond(withSuccess("""
                        {"accountId":"%s","paidOutMinor":12345,"payout":"CASH","closedAt":"2026-12-20T16:00:00Z"}
                        """.formatted(ACCOUNT), MediaType.APPLICATION_JSON));

        IssuerAccounts.Payout payout = client.closeAccount(ACCOUNT, CARD, null);

        assertThat(payout.paidOutMinor()).isEqualTo(12_345);
        assertThat(payout.payout()).isEqualTo("CASH");
        assertThat(payout.targetAccountId()).isNull();
        assertThat(payout.closedAt()).isEqualTo(Instant.parse("2026-12-20T16:00:00Z"));
        server.verify();
    }

    @Test
    void transfer_sends_the_target_account() {
        server.expect(requestTo(URL))
                .andExpect(content().json("{\"cardId\":\"" + CARD + "\",\"targetAccountId\":\"" + CURRENT + "\"}", true))
                .andRespond(withSuccess("""
                        {"accountId":"%s","paidOutMinor":500,"payout":"TRANSFER","targetAccountId":"%s",
                         "closedAt":"2026-12-20T16:00:00Z"}""".formatted(ACCOUNT, CURRENT), MediaType.APPLICATION_JSON));

        assertThat(client.closeAccount(ACCOUNT, CARD, CURRENT).targetAccountId()).isEqualTo(CURRENT);
        server.verify();
    }

    @Test
    void a_409_becomes_hold_pending() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"code\":\"HOLD_PENDING\"}"));

        assertThatThrownBy(() -> client.closeAccount(ACCOUNT, CARD, null))
                .isInstanceOfSatisfying(PrepaidClosureRefusedException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("HOLD_PENDING");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                });
    }

    @Test
    void a_422_keeps_the_issuer_s_code() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"code\":\"ACCOUNT_NOT_PREPAID\"}"));

        assertThatThrownBy(() -> client.closeAccount(ACCOUNT, CARD, null))
                .isInstanceOfSatisfying(PrepaidClosureRefusedException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("ACCOUNT_NOT_PREPAID");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                });
    }

    @Test
    void a_5xx_or_a_timeout_becomes_503_issuer_unavailable() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertThatThrownBy(() -> client.closeAccount(ACCOUNT, CARD, null))
                .isInstanceOfSatisfying(PrepaidClosureRefusedException.class,
                        e -> assertThat(e.getCode()).isEqualTo("ISSUER_UNAVAILABLE"));

        server.reset();
        server.expect(requestTo(URL)).andRespond(withException(new SocketTimeoutException("Read timed out")));
        assertThatThrownBy(() -> client.closeAccount(ACCOUNT, CARD, null))
                .isInstanceOfSatisfying(PrepaidClosureRefusedException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
