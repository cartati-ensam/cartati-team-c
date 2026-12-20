package com.cartati.issuer.reconciliation.exception;

import java.net.URI;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The errors of this module only (ADR-0004), as RFC 7807 problems. Before the handler of the authorization
 * module, which covers the whole service: without the order, it would turn this 404 into a 500. The common
 * errors (invalid date: 400) are left to it.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "com.cartati.issuer.reconciliation")
public class ReconciliationExceptionHandler {

    @ExceptionHandler(ReportNotFoundException.class)
    public ProblemDetail handleReportNotFound(ReportNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                "Aucune réconciliation pour cette date");
        problem.setType(URI.create("https://cartati/errors/not-found"));
        problem.setTitle("Rapport introuvable");
        problem.setProperty("code", "NOT_FOUND");
        return problem;
    }
}
