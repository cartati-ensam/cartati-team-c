package com.cartati.issuer.reconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import com.cartati.issuer.reconciliation.domain.RecordType;
import com.cartati.issuer.reconciliation.dto.ClearingFile;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;
import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;

/**
 * The clearing file is accepted whole or refused (CFL-116). Starts from the shared sample
 * (stubs/clearing-file) and breaks one rule at a time. No Spring, no Docker.
 */
class ClearingFileReaderTest {

    /** Tests run in backend/issuer-service. */
    private static final Path SAMPLE = Path.of("..", "..", "stubs", "clearing-file", "sample-clearing-2027-01-15.json");

    private static String sample;

    private final ClearingFileReader reader = new ClearingFileReader(Jackson2ObjectMapperBuilder.json().build());

    @BeforeAll
    static void loadSample() throws IOException {
        sample = Files.readString(SAMPLE);
    }

    @Test
    void the_sample_file_is_read() {
        ClearingFile file = read(sample);

        assertThat(file.fileId()).isEqualTo("CLR-20270115");
        assertThat(file.transactions()).hasSize(4);
        assertThat(file.transactions().get(0).type()).isEqualTo(RecordType.REFUND);
        assertThat(file.transactions().get(0).amountMinor()).isEqualTo(3_000L);
    }

    @Test
    void a_day_without_any_movement_is_a_valid_file() {
        String empty = """
                {"fileId":"CLR-20270115","businessDate":"2027-01-15","generatedAt":"2027-01-15T23:30:00Z",
                 "currency":"MAD","transactions":[],"totals":{"count":0,"amountMinor":0}}
                """;

        assertThat(reader.read(bytes(empty), event(sha256(empty), 0, 0L)).transactions()).isEmpty();
    }

    @Test
    void a_changed_file_is_refused_before_it_is_parsed() {
        String truncated = sample.substring(0, sample.length() / 2);

        assertThatThrownBy(() -> reader.read(bytes(truncated), event(sha256(sample), 4, 25_040L)))
                .isInstanceOf(InvalidClearingFileException.class).hasMessageContaining("sha256");
    }

    /** The hash is right in each case: the file itself was produced wrong. */
    @ParameterizedTest(name = "{2}")
    @CsvSource(delimiter = '|', textBlock = """
            "count": 4            | "count": 5               | totals.count differs
            "amountMinor": 25040  | "amountMinor": 1         | totals.amountMinor differs
            "amountMinor": 8000   | "amountMinor": 7000      | not the sum of the lines
            "amountMinor": 8000   | "amountMinor": 0         | not positive
            "amountMinor": 8000   | "amountMinor": 8000.50   | unreadable JSON
            "type": "REFUND"      | "type": "TOPUP"          | unreadable JSON
            "type": "REFUND"      | "type": "CAPTURE"        | is not its transactionId
            "type": "REFUND"      | "typo": "REFUND"         | type missing
            "currency": "MAD"     | "currency": "EUR"        | currency differs
            CLR-20270115          | CLR-20270116             | fileId does not match
            2027-01-15",          | 2027-01-16",             | businessDate differs
            """)
    void a_file_that_breaks_one_rule_is_refused(String original, String broken, String reason) {
        assertThat(sample).contains(original);

        assertThatThrownBy(() -> read(sample.replace(original, broken)))
                .isInstanceOf(InvalidClearingFileException.class).hasMessageContaining(reason);
    }

    @Test
    void the_same_operation_twice_is_refused() {
        // the third payment takes the ids of the second one
        String duplicate = sample.replace("1f0c5d2e3a46", "1f0c5d2e3a45");

        assertThatThrownBy(() -> read(duplicate))
                .isInstanceOf(InvalidClearingFileException.class).hasMessageContaining("already in the file");
    }

    @Test
    void the_error_never_quotes_the_file() {
        assertThatThrownBy(() -> read(sample.replace("\"amountMinor\": 8000", "\"amountMinor\": oops")))
                .isInstanceOf(InvalidClearingFileException.class)
                .hasMessageNotContaining("4970").hasNoCause();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Reads the content with the event of the sample, and the right hash for this content. */
    private ClearingFile read(String content) {
        return reader.read(bytes(content), event(sha256(content), 4, 25_040L));
    }

    private static ClearingFileReadyEvent event(String sha256, int count, long totalMinor) {
        return new ClearingFileReadyEvent(UUID.randomUUID(), "clearing.file.ready", "1.0",
                Instant.parse("2027-01-15T23:30:00Z"), "CLR-20270115", LocalDate.of(2027, 1, 15),
                "/api/clearing/files/2027-01-15", count, totalMinor, "MAD", sha256);
    }

    private static byte[] bytes(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(content)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
