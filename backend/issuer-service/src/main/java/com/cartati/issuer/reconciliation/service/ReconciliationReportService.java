package com.cartati.issuer.reconciliation.service;

import java.time.LocalDate;

import org.springframework.stereotype.Service;

import com.cartati.issuer.reconciliation.dto.ReconciliationReport;
import com.cartati.issuer.reconciliation.exception.ReportNotFoundException;
import com.cartati.issuer.reconciliation.repository.ReconciliationRepository;

/** Reads the report written by the batch (CFL-118). Never starts a reconciliation. */
@Service
public class ReconciliationReportService {

    private final ReconciliationRepository runs;

    public ReconciliationReportService(ReconciliationRepository runs) {
        this.runs = runs;
    }

    public ReconciliationReport find(LocalDate day) {
        return runs.findRun(day)
                .map(run -> new ReconciliationReport(day, run.status(), run.matchedCount(), run.mismatchCount(),
                        runs.findDiscrepancies(run.id())))
                .orElseThrow(ReportNotFoundException::new);
    }
}
