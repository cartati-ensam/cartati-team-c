package com.cartati.issuer.reconciliation.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * The end-of-day file of switch-service (contracts/clearing-file.schema.json), reduced to what the
 * reconciliation needs. Build it with ClearingFileReader only: it checks the file first.
 */
public record ClearingFile(
        String fileId,
        LocalDate businessDate,
        String currency,
        List<ClearingLine> transactions,
        Totals totals) {

    /** Control totals. amountMinor = sum of CAPTURE minus sum of REFUND, so it can be negative. */
    public record Totals(Integer count, Long amountMinor) {
    }
}
