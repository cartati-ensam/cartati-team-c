package com.cartati.issuer.reconciliation.domain;

/**
 * Kind of money movement, in the words of the clearing file (contracts/clearing-file.schema.json).
 * The amount is always positive: the direction comes from the type.
 * <ul>
 *   <li>CAPTURE: the cardholder paid (operationId = transactionId).</li>
 *   <li>REFUND: money given back (operationId = refundId, transactionId = the original payment).</li>
 * </ul>
 */
public enum RecordType {
    CAPTURE, REFUND
}
