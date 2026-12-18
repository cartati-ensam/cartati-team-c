package com.cartati.issuer.reconciliation.service;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.cartati.issuer.reconciliation.domain.RecordType;
import com.cartati.issuer.reconciliation.dto.ClearingFile;
import com.cartati.issuer.reconciliation.dto.ClearingLine;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;
import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Turns the downloaded bytes into a ClearingFile, or refuses them (CFL-116). All or nothing: a file with one
 * wrong line would produce false differences in the report.
 *
 * <pre>
 *   1. SHA-256 of the raw bytes = the one of the event       (before any parsing: same bytes as switch-service)
 *   2. same fileId, date, currency and totals as the event
 *   3. every line is complete, and (operationId, type) is unique
 *   4. the control totals are those of the lines
 * </pre>
 */
@Component
public class ClearingFileReader {

    private final ObjectMapper json;

    public ClearingFileReader(ObjectMapper json) {
        this.json = json.copy()
                // fields this module does not need (maskedPan...) and future optional ones
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                // 150.50 must be refused, not silently cut to 150 cents
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    /** @throws InvalidClearingFileException when one rule is broken */
    public ClearingFile read(byte[] content, ClearingFileReadyEvent event) {
        require(sha256(content).equals(event.sha256()), "sha256 differs from the event");
        ClearingFile file = parse(content);
        checkHeader(file, event);
        checkLines(file.transactions());
        checkTotals(file);
        return file;
    }

    private ClearingFile parse(byte[] content) {
        ClearingFile file;
        try {
            file = json.readValue(content, ClearingFile.class);
        } catch (IOException e) {
            // only the kind of failure: a Jackson message quotes the file, which holds masked card numbers
            throw new InvalidClearingFileException("unreadable JSON (" + e.getClass().getSimpleName() + ")");
        }
        require(file != null, "empty file");
        return file;
    }

    private static void checkHeader(ClearingFile file, ClearingFileReadyEvent event) {
        require(file.businessDate() != null, "businessDate missing");
        require(file.businessDate().equals(event.businessDate()), "businessDate differs from the event");
        String expectedId = "CLR-" + file.businessDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        require(expectedId.equals(file.fileId()), "fileId does not match businessDate");
        require(file.fileId().equals(event.fileId()), "fileId differs from the event");
        require(file.currency() != null && file.currency().equals(event.currency()), "currency differs from the event");
        require(file.transactions() != null, "transactions missing");
        require(file.totals() != null, "totals missing");
        require(Objects.equals(file.totals().count(), event.transactionCount()), "totals.count differs from the event");
        require(Objects.equals(file.totals().amountMinor(), event.totalAmountMinor()),
                "totals.amountMinor differs from the event");
    }

    private static void checkLines(List<ClearingLine> lines) {
        record Key(UUID operationId, RecordType type) {
        }
        Set<Key> seen = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            ClearingLine line = lines.get(i);
            String where = "transactions[" + i + "]: ";
            require(line != null, where + "empty line");
            require(line.transactionId() != null, where + "transactionId missing");
            require(line.operationId() != null, where + "operationId missing");
            require(line.type() != null, where + "type missing");
            require(line.amountMinor() != null && line.amountMinor() > 0, where + "amountMinor missing or not positive");
            require(line.type() != RecordType.CAPTURE || line.operationId().equals(line.transactionId()),
                    where + "operationId of a CAPTURE is not its transactionId");
            require(seen.add(new Key(line.operationId(), line.type())), where + "operation already in the file");
        }
    }

    private static void checkTotals(ClearingFile file) {
        long net = 0;
        try {
            for (ClearingLine line : file.transactions()) {
                net = line.type() == RecordType.CAPTURE
                        ? Math.addExact(net, line.amountMinor())
                        : Math.subtractExact(net, line.amountMinor());
            }
        } catch (ArithmeticException e) {
            throw new InvalidClearingFileException("amounts too large");
        }
        require(Objects.equals(file.totals().count(), file.transactions().size()),
                "totals.count is not the number of lines");
        require(Objects.equals(file.totals().amountMinor(), net), "totals.amountMinor is not the sum of the lines");
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is in every JVM", e);
        }
    }

    private static void require(boolean rule, String reason) {
        if (!rule) {
            throw new InvalidClearingFileException(reason);
        }
    }
}
