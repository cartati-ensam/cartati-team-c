package com.cartati.issuer.reconciliation.service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.common.money.Money;
import com.cartati.issuer.authorization.service.HoldService;
import com.cartati.issuer.authorization.service.HoldService.Settlement;
import com.cartati.issuer.authorization.service.IssuerOperationService;
import com.cartati.issuer.authorization.service.IssuerOperationService.IssuerOperation;
import com.cartati.issuer.reconciliation.client.ClearingFileClient;
import com.cartati.issuer.reconciliation.domain.RecordType;
import com.cartati.issuer.reconciliation.domain.RefusalReason;
import com.cartati.issuer.reconciliation.dto.ClearingFile;
import com.cartati.issuer.reconciliation.dto.ClearingLine;
import com.cartati.issuer.reconciliation.exception.InvalidClearingFileException;
import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;
import com.cartati.issuer.reconciliation.repository.ReconciliationRepository;
import com.cartati.issuer.reconciliation.repository.ReconciliationRepository.OperationRow;

/**
 * The evening batch (CFL-116): debits the captured payments of the clearing file (CFL-159), then compares the file
 * with the issuer's own operations.
 *
 * <pre>
 *   1. day already COMPLETED          -> nothing to do (the event may be published again)
 *   2. download and check the file    -> outside any transaction: no database connection held meanwhile
 *   3. debit each CAPTURE line        -> one short transaction per payment, in HoldService
 *   4. ONE transaction: take the run, store both sides, compare, write the report, COMPLETED
 * </pre>
 *
 * Can be run again safely: a payment is debited once even if the file is read again, and step 4 is all or nothing.
 * A failure leaves only a FAILED run without any line, and the next delivery of the event starts it again.
 * The report (CFL-117) is the table discrepancies: one row per operation missing on one side or with another
 * amount; mismatch_count is its number of rows. A refused capture is one of them, with its reason (CFL-160).
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    private static final Pattern SCHEMA_VERSION = Pattern.compile("1\\.[0-9]+");

    public enum Outcome {
        COMPLETED,
        /** This day was reconciled before: nothing changed. */
        ALREADY_RECONCILED
    }

    private final ClearingFileClient client;
    private final ClearingFileReader reader;
    private final HoldService holds;
    private final IssuerOperationService issuerOperations;
    private final ReconciliationRepository runs;
    private final TransactionTemplate transaction;

    public ReconciliationService(ClearingFileClient client, ClearingFileReader reader, HoldService holds,
                                 IssuerOperationService issuerOperations, ReconciliationRepository runs,
                                 TransactionTemplate transaction) {
        this.client = client;
        this.reader = reader;
        this.holds = holds;
        this.issuerOperations = issuerOperations;
        this.runs = runs;
        this.transaction = transaction;
    }

    public Outcome reconcile(ClearingFileReadyEvent event) {
        check(event);
        LocalDate day = event.businessDate();
        if (runs.isCompleted(day)) {
            runs.recordEvent(event.eventId());
            return Outcome.ALREADY_RECONCILED;
        }
        try {
            ClearingFile file = reader.read(client.download(event.downloadPath()), event);
            Map<UUID, RefusalReason> refusals = settleCaptures(file);
            return transaction.execute(status -> runBatch(event, file, refusals));
        } catch (RuntimeException e) {
            markFailed(day, e);
            throw e;
        }
    }

    /**
     * Debits each captured payment. Before the comparison, which uses the captured amounts. A REFUND line is left
     * out: the account was credited when the refund was made.
     *
     * <p>A refused line changes nothing and does not stop the file: the comparison puts it in the report. A line
     * that fails does not stop the others either, then the day fails, so that it is run again.
     *
     * @return the refused captures and their reason, by transactionId
     */
    private Map<UUID, RefusalReason> settleCaptures(ClearingFile file) {
        Map<UUID, RefusalReason> refusals = new HashMap<>();
        RuntimeException failure = null;
        for (ClearingLine line : file.transactions()) {
            if (line.type() != RecordType.CAPTURE) {
                continue;
            }
            try {
                Money captured = Money.ofMinor(line.amountMinor(), file.currency());
                refusalOf(holds.settleCapture(line.transactionId(), captured))
                        .ifPresent(reason -> refusals.put(line.transactionId(), reason));
            } catch (RuntimeException e) {
                log.error("Capture en échec (transactionId={})", line.transactionId(), e);
                failure = failure == null ? e : failure;
            }
        }
        if (failure != null) {
            throw failure;
        }
        if (!refusals.isEmpty()) {
            log.warn("Compensation {} : {} captures refusées, voir le rapport d'écarts", file.fileId(),
                    refusals.size());
        }
        return refusals;
    }

    /** The authorization module's answer, in the words of the report. A new answer does not compile until added here. */
    private static Optional<RefusalReason> refusalOf(Settlement answer) {
        return switch (answer) {
            case SETTLED, ALREADY_SETTLED -> Optional.empty();
            case UNKNOWN_PAYMENT -> Optional.of(RefusalReason.UNKNOWN_PAYMENT);
            case NOT_APPROVED -> Optional.of(RefusalReason.NOT_APPROVED);
            case REVERSED -> Optional.of(RefusalReason.REVERSED);
            case RELEASED -> Optional.of(RefusalReason.RELEASED);
            case ABOVE_AUTHORIZED_AMOUNT -> Optional.of(RefusalReason.ABOVE_AUTHORIZED_AMOUNT);
            case OTHER_CURRENCY -> Optional.of(RefusalReason.OTHER_CURRENCY);
            case OTHER_AMOUNT -> Optional.of(RefusalReason.OTHER_AMOUNT);
        };
    }

    private Outcome runBatch(ClearingFileReadyEvent event, ClearingFile file, Map<UUID, RefusalReason> refusals) {
        runs.recordEvent(event.eventId());
        Optional<UUID> run = runs.takeRun(file.businessDate());
        if (run.isEmpty()) {
            return Outcome.ALREADY_RECONCILED;   // completed by another delivery in the meantime
        }
        UUID runId = run.get();
        List<UUID> operationIds = file.transactions().stream().map(ClearingLine::operationId).toList();

        runs.saveClearingRecords(runId, file.transactions().stream()
                .map(line -> new OperationRow(line.transactionId(), line.operationId(), line.type(), line.amountMinor()))
                .toList());
        runs.saveIssuerRecords(runId, issuerOperations.findByDayOrOperationIds(file.businessDate(), operationIds)
                .stream().map(ReconciliationService::toRow).toList());

        int matched = runs.countMatched(runId);
        int mismatched = runs.saveDiscrepancies(runId);
        if (runs.saveRefusalReasons(runId, refusals) != refusals.size()) {
            // same amount on both sides but not debited (another currency): never report it as matched
            throw new IllegalStateException("A refused capture is not in the report");
        }
        runs.complete(runId, matched, mismatched);
        log.info("Réconciliation {} : {} opérations concordantes, {} en écart",
                file.fileId(), matched, mismatched);
        return Outcome.COMPLETED;
    }

    /** The issuer's words translated into those of the clearing file. */
    private static OperationRow toRow(IssuerOperation operation) {
        RecordType type = switch (operation.kind()) {
            case PAYMENT -> RecordType.CAPTURE;
            case REFUND -> RecordType.REFUND;
        };
        return new OperationRow(operation.transactionId(), operation.operationId(), type, operation.amountMinor());
    }

    private void markFailed(LocalDate day, RuntimeException cause) {
        log.warn("Réconciliation du {} en échec : {}", day, cause.getClass().getSimpleName());
        try {
            runs.fail(day);
        } catch (RuntimeException e) {
            cause.addSuppressed(e);   // the database may be the problem: keep the first cause
        }
    }

    /** What the batch needs from the event. Its totals, currency and hash are checked with the file. */
    private static void check(ClearingFileReadyEvent event) {
        require(event != null, "empty message");
        require(event.eventId() != null, "eventId missing");
        require(ClearingFileReadyEvent.TYPE.equals(event.eventType()), "eventType is not " + ClearingFileReadyEvent.TYPE);
        require(event.schemaVersion() != null && SCHEMA_VERSION.matcher(event.schemaVersion()).matches(),
                "schemaVersion is not 1.x");
        require(event.businessDate() != null, "businessDate missing");
        require(("/api/clearing/files/" + event.businessDate()).equals(event.downloadPath()),
                "downloadPath is not the one of businessDate");
    }

    private static void require(boolean rule, String reason) {
        if (!rule) {
            throw new InvalidClearingFileException("event: " + reason);
        }
    }
}
