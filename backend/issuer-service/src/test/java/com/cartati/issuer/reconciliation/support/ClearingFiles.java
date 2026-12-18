package com.cartati.issuer.reconciliation.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.stream.Collectors;

import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;

/** Builds a clearing file and its event the way switch-service must (contracts/clearing-file.schema.json). */
public record ClearingFiles(LocalDate day, byte[] content, int count, long netMinor) {

    public record Line(UUID transactionId, UUID operationId, String type, long amountMinor) {

        public static Line capture(UUID transactionId, long amountMinor) {
            return new Line(transactionId, transactionId, "CAPTURE", amountMinor);
        }

        public static Line refund(UUID transactionId, UUID refundId, long amountMinor) {
            return new Line(transactionId, refundId, "REFUND", amountMinor);
        }

        private String json() {
            return """
                    {"transactionId":"%s","operationId":"%s","type":"%s","maskedPan":"4970********1234",\
                    "amountMinor":%d,"acquirerId":"ACQ01","issuerId":"ISS01"}""".formatted(
                    transactionId, operationId, type, amountMinor);
        }
    }

    public static ClearingFiles of(LocalDate day, Line... lines) {
        long net = Arrays.stream(lines)
                .mapToLong(line -> "REFUND".equals(line.type()) ? -line.amountMinor() : line.amountMinor()).sum();
        String json = """
                {"fileId":"%s","businessDate":"%s","generatedAt":"%sT23:30:00Z","currency":"MAD",
                 "transactions":[%s],"totals":{"count":%d,"amountMinor":%d}}
                """.formatted(fileId(day), day, day,
                Arrays.stream(lines).map(Line::json).collect(Collectors.joining(",")), lines.length, net);
        return new ClearingFiles(day, json.getBytes(StandardCharsets.UTF_8), lines.length, net);
    }

    public String path() {
        return "/api/clearing/files/" + day;
    }

    /** A new event for this file: switch-service may publish several for the same one. */
    public ClearingFileReadyEvent event() {
        return new ClearingFileReadyEvent(UUID.randomUUID(), "clearing.file.ready", "1.0", Instant.now(),
                fileId(day), day, path(), count, netMinor, "MAD", sha256(content));
    }

    private static String fileId(LocalDate day) {
        return "CLR-" + day.format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
