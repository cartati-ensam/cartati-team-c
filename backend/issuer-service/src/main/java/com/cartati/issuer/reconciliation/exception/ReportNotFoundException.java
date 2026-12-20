package com.cartati.issuer.reconciliation.exception;

/** 404: no reconciliation ran for this day (CFL-118). */
public class ReportNotFoundException extends RuntimeException {

    public ReportNotFoundException() {
        super("No reconciliation for this day");
    }
}
