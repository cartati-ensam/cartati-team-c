package com.cartati.card.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

import brave.handler.MutableSpan;
import brave.handler.SpanHandler;
import brave.propagation.TraceContext;

/**
 * CFL-54: a payment can be found in Zipkin by its transactionId.
 * Tracing is ON here (the other tests turn it off). Finished spans are caught in memory instead of
 * being sent to Zipkin.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cartati.consumers.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.actuate.autoconfigure.tracing.zipkin.ZipkinAutoConfiguration"
})
@AutoConfigureMockMvc
@AutoConfigureObservability(metrics = false)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransactionTracingIntegrationTest {

    private static final String VERIFY = "/internal/v1/cards/verify";
    private static final String PAN = "4970101234567897";
    private static final String CVV = "391";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @TestConfiguration
    static class SpanCatcher {
        static final List<MutableSpan> SPANS = new CopyOnWriteArrayList<>();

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
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void clearSpans() {
        SpanCatcher.SPANS.clear();
    }

    @Test
    void verifySpanIsTaggedWithTheTransactionIdFromTheBody() throws Exception {
        UUID transactionId = UUID.randomUUID();

        mvc.perform(verify(transactionId)).andExpect(status().isOk());

        assertThat(serverSpan().tags()).containsEntry("transactionId", transactionId.toString());
    }

    @Test
    void callerTraceIsContinuedSoTheWholePaymentIsOneTrace() throws Exception {
        UUID transactionId = UUID.randomUUID();
        String callerTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";

        // what issuer-service sends once it has the same tracing config: W3C traceparent + baggage header
        mvc.perform(verify(transactionId)
                        .header("traceparent", "00-" + callerTraceId + "-00f067aa0ba902b7-01")
                        .header("transactionId", transactionId.toString()))
                .andExpect(status().isOk());

        MutableSpan span = serverSpan();
        assertThat(span.traceId()).isEqualTo(callerTraceId);
        assertThat(span.tags()).containsEntry("transactionId", transactionId.toString());
    }

    @Test
    void logLinesCarryTheTransactionId(CapturedOutput output) throws Exception {
        UUID transactionId = UUID.randomUUID();

        mvc.perform(verify(transactionId)).andExpect(status().isOk());

        assertThat(output.getAll()).contains("txn=" + transactionId);
    }

    @Test
    void noCardSecretInAnySpan() throws Exception {
        mvc.perform(verify(UUID.randomUUID())).andExpect(status().isOk());

        assertThat(SpanCatcher.SPANS).isNotEmpty();
        for (MutableSpan span : SpanCatcher.SPANS) {
            assertThat(span.toString()).doesNotContain(PAN);
            span.tags().forEach((key, value) -> assertThat(value).as("tag " + key).isNotEqualTo(CVV));
        }
    }

    private MockHttpServletRequestBuilder verify(UUID transactionId) throws Exception {
        Map<String, Object> body = Map.of(
                "transactionId", transactionId,
                "pan", PAN,
                "expiry", "12/29",
                "cvv", CVV,
                "channel", "ECOMMERCE",
                "amountMinor", 15000,
                "merchantId", "M-TRACE");
        return post(VERIFY).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }

    /** The span the HTTP server opened for POST /internal/v1/cards/verify. */
    private MutableSpan serverSpan() {
        return SpanCatcher.SPANS.stream()
                .filter(s -> s.kind() == brave.Span.Kind.SERVER)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no server span recorded, spans: " + SpanCatcher.SPANS));
    }
}
