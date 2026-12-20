package com.cartati.issuer.reconciliation.web;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.reconciliation.dto.ReconciliationReport;
import com.cartati.issuer.reconciliation.service.ReconciliationReportService;

/**
 * GET /api/reconciliation/reports/{date} (CFL-118): the discrepancies of one day, for the back-office page.
 * Through the gateway, which keeps /api/reconciliation/** for the ADMIN role (401, 403).
 * 200, 400 invalid date, 404 day not reconciled.
 */
@RestController
@RequestMapping("/api/reconciliation/reports")
public class ReconciliationReportController {

    private final ReconciliationReportService reports;

    public ReconciliationReportController(ReconciliationReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/{date}")
    public ReconciliationReport report(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reports.find(date);
    }
}
