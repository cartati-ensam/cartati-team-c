package com.cartati.issuer.reconciliation.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.cartati.issuer.reconciliation.domain.RecordType;
import com.cartati.issuer.reconciliation.domain.RefusalReason;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The report of one day for the back-office page (CFL-118), as ReconciliationReport in
 * contracts/issuer-service.provides-to.cardholder-app.yaml. The enums are the values of the tables (V100).
 */
public record ReconciliationReport(LocalDate date, Status status, int matchedCount, int mismatchCount,
                                   List<Discrepancy> discrepancies) {

    public enum Status { RUNNING, COMPLETED, FAILED }

    public enum Kind { MISSING_AT_CLEARING, MISSING_AT_ISSUER, AMOUNT_MISMATCH }

    public enum DiscrepancyStatus { OPEN, RESOLVED }

    /**
     * Left out of the JSON when null: the amount of the side where the operation is missing, and the refusal reason
     * when the difference does not come from a refused capture.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Discrepancy(UUID transactionId, UUID operationId, RecordType type, Kind kind,
                              Long clearingAmountMinor, Long issuerAmountMinor, RefusalReason refusalReason,
                              DiscrepancyStatus status) {
    }
}
