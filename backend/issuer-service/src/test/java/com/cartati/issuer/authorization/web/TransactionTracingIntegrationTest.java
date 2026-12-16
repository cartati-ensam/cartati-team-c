package com.cartati.issuer.authorization.web;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.cartati.issuer.authorization.support.FakeOtpCodeGenerator;
import com.cartati.issuer.authorization.support.LogCapture;
import com.sun.net.httpserver.HttpServer;

import brave.handler.MutableSpan;
import brave.handler.SpanHandler;
import brave.propagation.TraceContext;

/**
 * CFL-54: a payment can be found in Zipkin by its transactionId, and issuer-service and
 * card-service appear in the SAME trace.
 *
 * Tracing is ON here (the other tests turn it off). Finished spans are caught in memory instead of
 * being sent to Zipkin. Unlike the other tests, the REAL card-service HTTP client is used, against a
 * small fake card-service that records the headers it receives: that is what proves the trace and
 * the transactionId really leave issuer-service.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.card-service.load-balanced=false",
        "spring.autoconfigure.exclude=org.springframework.boot.actuate.autoconfigure.tracing.zipkin.ZipkinAutoConfiguration"
})
@AutoConfigureMockMvc
@AutoConfigureObservability(metrics = false)
@Testcontainers
class TransactionTracingIntegrationTest {

    private static final String AUTHORIZATIONS = "/api/issuer/authorizations";
    private static final String PAN = "4970101234561234";
    private static final String CVV = "987";
    private static final String OTP = FakeOtpCodeGenerator.CODE;
    private static final String CARD_ID = "11111111-2222-3333-4444-555555555555";
    /** The card check of contracts/issuer-card.yaml, as CardServiceClient calls it. */
    private static final String VERIFY_PATH = "/internal/v1/cards/verify";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    /** The fake card-service: always "OK" for the same card, and keeps the headers of every call. */
    static final HttpServer FAKE_CARD_SERVICE;
    static final List<Map<String, List<String>>> HEADERS_RECEIVED = new CopyOnWriteArrayList<>();

    static {
        try {
            FAKE_CARD_SERVICE = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        FAKE_CARD_SERVICE.createContext(VERIFY_PATH, exchange -> {
            HEADERS_RECEIVED.add(Map.copyOf(exchange.getRequestHeaders()));
            exchange.getRequestBody().readAllBytes();
            byte[] answer = """
                    { "transactionId": "3f2b8c1e-7a4d-4e8b-9c2a-1d5e6f7a8b9c", "result": "OK",
                      "cardId": "%s", "accountId": "66666666-7777-8888-9999-000000000000",
                      "productType": "CLASSIC", "status": "ACTIVE",
                      "maskedPan": "497010******1234", "checkedAt": "2027-02-14T10:00:00Z" }
                    """.formatted(CARD_ID).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        FAKE_CARD_SERVICE.start();
    }

    @DynamicPropertySource
    static void cardServiceUrl(DynamicPropertyRegistry registry) {
        registry.add("cartati.card-service.url",
                () -> "http://localhost:" + FAKE_CARD_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopFakeCardService() {
        FAKE_CARD_SERVICE.stop(0);
    }

    @TestConfiguration
    static class TracingTestBeans {
        static final List<MutableSpan> SPANS = new CopyOnWriteArrayList<>();

        /** Keeps the finished spans in memory instead of sending them to Zipkin. */
        @Bean
        SpanHandler catchFinishedSpans() {
            return new SpanHandler() {
                @Override
                public boolean end(TraceContext context, MutableSpan span, Cause cause) {
                    SPANS.add(span);
                    return true;
                }
            };
        }

        /** A known one-time code, for the test that sends it. */
        @Bean
        @Primary
        FakeOtpCodeGenerator fakeOtpCodeGenerator() {
            return new FakeOtpCodeGenerator();
        }
    }

    @Autowired MockMvc mvc;

    private LogCapture logs;

    @BeforeEach
    void clear() {
        TracingTestBeans.SPANS.clear();
        HEADERS_RECEIVED.clear();
        logs = LogCapture.start();
    }

    @AfterEach
    void stopCapturingLogs() {
        logs.close();
    }

    // ── Zipkin: find a payment by its transactionId ─────────────────────────

    @Test
    void the_authorization_span_is_tagged_with_the_transaction_id() throws Exception {
        UUID transactionId = UUID.randomUUID();

        authorize(terminal(transactionId)).andExpect(status().isOk());

        assertThat(serverSpan("POST").tags()).containsEntry("transactionId", transactionId.toString());
    }

    @Test
    void the_status_read_by_the_switch_is_tagged_too() throws Exception {
        UUID transactionId = UUID.randomUUID();
        authorize(terminal(transactionId)).andExpect(status().isOk());
        TracingTestBeans.SPANS.clear();

        mvc.perform(get(AUTHORIZATIONS + "/" + transactionId)).andExpect(status().isOk());

        assertThat(serverSpan("GET").tags()).containsEntry("transactionId", transactionId.toString());
    }

    // ── one trace for the whole payment ─────────────────────────────────────

    @Test
    void the_trace_of_the_switch_is_continued() throws Exception {
        UUID transactionId = UUID.randomUUID();
        String switchTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";

        // what switch-service sends with the same tracing config: W3C traceparent + baggage header
        authorize(terminal(transactionId)
                .header("traceparent", "00-" + switchTraceId + "-00f067aa0ba902b7-01")
                .header("transactionId", transactionId.toString()))
                .andExpect(status().isOk());

        MutableSpan span = serverSpan("POST");
        assertThat(span.traceId()).isEqualTo(switchTraceId);
        assertThat(span.tags()).containsEntry("transactionId", transactionId.toString());
    }

    @Test
    void the_call_to_card_service_carries_the_same_trace_and_the_transaction_id() throws Exception {
        UUID transactionId = UUID.randomUUID();

        authorize(terminal(transactionId)).andExpect(status().isOk());

        assertThat(HEADERS_RECEIVED).hasSize(1);
        Map<String, List<String>> headers = HEADERS_RECEIVED.get(0);
        // the baggage header: card-service tags its own span with the same id
        assertThat(header(headers, "transactionId")).isEqualTo(transactionId.toString());
        // W3C traceparent = 00-<traceId>-<spanId>-01: card-service continues OUR trace
        String traceId = serverSpan("POST").traceId();
        assertThat(header(headers, "traceparent")).startsWith("00-" + traceId + "-");
    }

    // ── never a secret in the trace ─────────────────────────────────────────

    @Test
    void no_pan_cvv_or_otp_in_any_span_nor_in_the_headers_sent_to_card_service() throws Exception {
        UUID transactionId = UUID.randomUUID();

        // an online payment: first call, then the same transactionId with the one-time code
        authorize(ecommerce(transactionId, null)).andExpect(status().isOk());
        authorize(ecommerce(transactionId, OTP)).andExpect(status().isOk());

        assertThat(TracingTestBeans.SPANS).isNotEmpty();
        for (MutableSpan span : TracingTestBeans.SPANS) {
            assertThat(span.toString()).as("span " + span.name())
                    .doesNotContain(PAN)
                    .doesNotContainPattern(alone(OTP))
                    .doesNotContainPattern(alone(CVV));
        }
        assertThat(HEADERS_RECEIVED).hasSize(2);
        for (Map<String, List<String>> headers : HEADERS_RECEIVED) {
            assertThat(headers.toString()).as("headers sent to card-service")
                    .doesNotContain(PAN)
                    .doesNotContainPattern(alone(OTP))
                    .doesNotContainPattern(alone(CVV));
        }
    }

    // ── logs ────────────────────────────────────────────────────────────────

    @Test
    void with_tracing_on_the_log_lines_still_carry_the_transaction_id() throws Exception {
        UUID transactionId = UUID.randomUUID();

        authorize(terminal(transactionId)).andExpect(status().isOk());

        assertThat(logs.text()).contains("txn=" + transactionId + " Décision");
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private ResultActions authorize(MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request);
    }

    private static MockHttpServletRequestBuilder terminal(UUID transactionId) {
        return post(AUTHORIZATIONS).contentType(MediaType.APPLICATION_JSON).content(body(transactionId, "TERMINAL", ""));
    }

    private static MockHttpServletRequestBuilder ecommerce(UUID transactionId,
                                                                                                  String otp) {
        String otpField = otp == null ? "" : "\"otp\": \"" + otp + "\", ";
        return post(AUTHORIZATIONS).contentType(MediaType.APPLICATION_JSON)
                .content(body(transactionId, "ECOMMERCE", otpField));
    }

    private static String body(UUID transactionId, String channel, String otpField) {
        return """
                { "transactionId": "%s", "amountMinor": 20000, "currency": "MAD",
                  "pan": "%s", "expiry": "12/27", "cvv": "%s", %s"channel": "%s",
                  "merchantId": "M-001", "merchantCountry": "MA", "requestedAt": "2027-02-14T10:00:00Z" }
                """.formatted(transactionId, PAN, CVV, otpField, channel);
    }

    /** The span the HTTP server opened for this request of the switch (POST or GET). */
    private static MutableSpan serverSpan(String method) {
        return TracingTestBeans.SPANS.stream()
                .filter(s -> s.kind() == brave.Span.Kind.SERVER)
                .filter(s -> method.equals(s.tags().get("method")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + method + " server span, spans: " + TracingTestBeans.SPANS));
    }

    /** HTTP header names are case-insensitive: "transactionId" may arrive as "Transactionid". */
    private static String header(Map<String, List<String>> headers, String name) {
        return headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(name))
                .map(e -> e.getValue().get(0))
                .findFirst()
                .orElseThrow(() -> new AssertionError("header " + name + " not sent, headers: " + headers));
    }
}
