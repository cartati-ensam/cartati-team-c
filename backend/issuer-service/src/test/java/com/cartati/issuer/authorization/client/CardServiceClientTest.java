package com.cartati.issuer.authorization.client;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.cartati.issuer.authorization.config.CardServiceProperties;
import com.cartati.issuer.authorization.config.TestRestClients;
import com.cartati.issuer.authorization.dto.AuthorizationRequest;
import com.cartati.issuer.authorization.dto.CardCheckResult;
import com.cartati.issuer.authorization.dto.CardVerificationRequest;
import com.cartati.issuer.authorization.dto.CardVerificationResponse;
import com.cartati.issuer.authorization.exception.CardServiceUnavailableException;
import com.cartati.issuer.authorization.support.LogCapture;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The live card check against a FAKE card-service (a small HTTP server built into Java):
 * no Docker, no real card-service. Each test chooses how the fake answers.
 * The logs are read from Logback (LogCapture), not from the console: no time stamps nor
 * other tests' lines, so the result does not depend on the order of the tests.
 */
class CardServiceClientTest {

    private static final String PAN = "4970101234561234";
    private static final String CVV = "987";
    private static final String BLOCKED_ANSWER = """
            { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "result": "BLOCKED",
              "cardId": "11111111-2222-3333-4444-555555555555",
              "accountId": "66666666-7777-8888-9999-000000000000",
              "productType": "CLASSIC", "status": "BLOCKED",
              "maskedPan": "497010******1234", "checkedAt": "2027-01-15T10:00:00Z" }
            """;

    /** What the fake card-service does with the next request. */
    private interface Behaviour {
        void answer(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private HttpServer fakeCardService;
    private volatile Behaviour behaviour;
    private volatile String receivedBody;
    private CardServiceClient client;
    private LogCapture logs;

    @BeforeEach
    void startFakeCardService() throws IOException {
        logs = LogCapture.start();
        fakeCardService = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeCardService.createContext(CardServiceClient.VERIFY_PATH, exchange -> {
            receivedBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                behaviour.answer(exchange);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                // the client already gave up (timeout test)
            } finally {
                exchange.close();
            }
        });
        fakeCardService.start();
        client = clientFor("http://localhost:" + fakeCardService.getAddress().getPort());
    }

    @AfterEach
    void stopFakeCardService() {
        fakeCardService.stop(0);
        logs.close();
    }

    @Test
    void a_normal_answer_is_read() {
        behaviour = exchange -> reply(exchange, 200, BLOCKED_ANSWER);

        CardVerificationResponse response = client.verify(request());

        assertThat(response.result()).isEqualTo(CardCheckResult.BLOCKED);
        assertThat(response.cardId()).isEqualTo(UUID.fromString("11111111-2222-3333-4444-555555555555"));
        assertThat(response.maskedPan()).isEqualTo("497010******1234");
    }

    @Test
    void a_slow_card_service_is_cut_at_500_ms() {
        behaviour = exchange -> {
            Thread.sleep(1_500);
            reply(exchange, 200, BLOCKED_ANSWER);
        };
        Instant start = Instant.now();

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);

        // gave up around 500 ms, long before the 1.5 s answer
        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofMillis(1_200));
    }

    @Test
    void a_stopped_card_service_is_unavailable() {
        fakeCardService.stop(0);

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void a_card_service_absent_from_eureka_is_unavailable() {
        // what Spring Cloud's load balancer throws when it knows no instance: not a RestClientException
        CardServiceClient noInstance = new CardServiceClient(RestClient.builder().baseUrl("http://card-service")
                .requestInterceptor((request, body, execution) -> {
                    throw new IllegalStateException("No instances available for card-service");
                }).build());

        assertThatThrownBy(() -> noInstance.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void a_server_error_is_unavailable() {
        behaviour = exchange -> reply(exchange, 500, "{\"code\":\"INTERNAL_ERROR\"}");

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void a_broken_answer_is_unavailable() {
        behaviour = exchange -> reply(exchange, 200, "{ pas du json");

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void an_answer_without_result_is_unavailable() {
        behaviour = exchange -> reply(exchange, 200, "{ \"transactionId\": \"3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c\" }");

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void an_unknown_result_value_is_unavailable() {
        behaviour = exchange -> reply(exchange, 200, BLOCKED_ANSWER.replace("\"BLOCKED\",", "\"NEW_VALUE\","));

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);
    }

    @Test
    void the_pan_reaches_card_service_but_never_the_logs() {
        behaviour = exchange -> reply(exchange, 200, BLOCKED_ANSWER);

        client.verify(request());

        assertThat(receivedBody).contains(PAN, CVV);                // sent to card-service, on purpose
        assertThat(logs.text()).contains("result=BLOCKED").doesNotContain(PAN).doesNotContainPattern(alone(CVV));
    }

    @Test
    void a_failure_never_logs_the_pan() {
        behaviour = exchange -> reply(exchange, 500, "{}");

        assertThatThrownBy(() -> client.verify(request())).isInstanceOf(CardServiceUnavailableException.class);

        assertThat(logs.text()).contains("Vérification de carte impossible")
                .doesNotContain(PAN).doesNotContainPattern(alone(CVV));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static CardServiceClient clientFor(String url) {
        CardServiceProperties properties = new CardServiceProperties(url, Duration.ofMillis(200),
                Duration.ofMillis(500), false);
        RestClient restClient = TestRestClients.cardService(RestClient.builder(), properties);
        return new CardServiceClient(restClient);
    }

    private static CardVerificationRequest request() {
        return CardVerificationRequest.from(new AuthorizationRequest(UUID.randomUUID(), 20_000L, "MAD", PAN,
                "12/27", CVV, null, AuthorizationRequest.Channel.ECOMMERCE, "M-001", "MA", Instant.now()));
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
