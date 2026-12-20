package com.cartati.issuer.reconciliation.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

import com.cartati.issuer.reconciliation.config.SwitchServiceClientConfig;
import com.cartati.issuer.reconciliation.config.SwitchServiceProperties;
import com.cartati.issuer.reconciliation.exception.ClearingFileUnavailableException;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/** The download against a FAKE switch-service (the small HTTP server of Java): no Docker, no real switch. */
class ClearingFileClientTest {

    private static final String TOKEN = "test-only-clearing-token-0123456789";
    private static final String PATH = "/api/clearing/files/2027-01-15";
    /** Spaces, new line and accent: they must arrive untouched, or the SHA-256 would change. */
    private static final byte[] FILE = "{ \"fileId\" :  \"CLR-20270115\",\r\n \"note\": \"é\" }\n"
            .getBytes(StandardCharsets.UTF_8);

    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch testDone = new CountDownLatch(1);
    private HttpServer fakeSwitch;
    private volatile HttpHandler behaviour;
    private volatile String requested;
    private volatile String authorization;

    @BeforeEach
    void startFakeSwitch() throws IOException {
        fakeSwitch = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeSwitch.createContext("/", exchange -> {
            calls.incrementAndGet();
            requested = exchange.getRequestMethod() + " " + exchange.getRequestURI();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            try (exchange) {
                behaviour.handle(exchange);
            }
        });
        fakeSwitch.start();
    }

    @AfterEach
    void stopFakeSwitch() {
        testDone.countDown();
        fakeSwitch.stop(0);
    }

    @Test
    void the_file_is_downloaded_byte_for_byte() {
        behaviour = answer(200, FILE);

        assertThat(client().download(PATH)).isEqualTo(FILE);
        assertThat(requested).isEqualTo("GET " + PATH);
    }

    @Test
    void the_shared_token_is_sent_to_the_switch() {   // without it the switch answers 401
        behaviour = answer(200, FILE);

        client().download(PATH);

        assertThat(authorization).isEqualTo("Bearer " + TOKEN);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 404, 500, 503})
    void an_http_error_is_unavailable_and_is_not_retried_here(int status) {
        behaviour = answer(status, "{}".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> client().download(PATH))
                .isInstanceOf(ClearingFileUnavailableException.class).hasMessage("HTTP " + status);
        assertThat(calls).hasValue(1);
    }

    @Test
    void an_empty_answer_is_unavailable() {
        behaviour = exchange -> exchange.sendResponseHeaders(200, -1);

        assertThatThrownBy(() -> client().download(PATH)).isInstanceOf(ClearingFileUnavailableException.class);
    }

    @Test
    void a_switch_that_does_not_answer_is_unavailable() {
        behaviour = exchange -> {
            try {
                testDone.await(10, TimeUnit.SECONDS);   // silent until the client has given up
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        assertThatThrownBy(() -> client().download(PATH)).isInstanceOf(ClearingFileUnavailableException.class);
    }

    @Test
    void a_stopped_switch_is_unavailable() {
        fakeSwitch.stop(0);

        assertThatThrownBy(() -> client().download(PATH)).isInstanceOf(ClearingFileUnavailableException.class);
    }

    @Test
    void a_switch_absent_from_eureka_is_unavailable() {
        // what Spring Cloud's BlockingLoadBalancerClient throws when no instance is registered
        RestClient noInstance = RestClient.builder().baseUrl("http://switch-service")
                .requestInterceptor((request, body, execution) -> {
                    throw new IllegalStateException("No instances available for switch-service");
                }).build();

        assertThatThrownBy(() -> new ClearingFileClient(noInstance).download(PATH))
                .isInstanceOf(ClearingFileUnavailableException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "http://other-host/api/clearing/files/2027-01-15", "/api/admin/fault-mode",
            "/api/clearing/files/../../admin", "/api/clearing/files/2027-01-15?x=1", "/api/clearing/files/2027-01-15\n"})
    void a_path_outside_the_contract_is_never_called(String path) {
        assertThatThrownBy(() -> client().download(path)).isInstanceOf(InvalidClearingFileException.class);
        assertThat(calls).hasValue(0);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ClearingFileClient client() {
        SwitchServiceProperties properties = new SwitchServiceProperties(
                "http://localhost:" + fakeSwitch.getAddress().getPort(),
                Duration.ofMillis(500), Duration.ofMillis(500), false, TOKEN);
        return new ClearingFileClient(SwitchServiceClientConfig.configure(RestClient.builder(), properties).build());
    }

    private static HttpHandler answer(int status, byte[] body) {
        return exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        };
    }
}
