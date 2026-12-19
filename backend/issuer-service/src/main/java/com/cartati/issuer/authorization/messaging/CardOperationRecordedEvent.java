package com.cartati.issuer.authorization.messaging;

import java.time.Instant;
import java.util.UUID;

import com.cartati.issuer.authorization.domain.RefusalCode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Event card.operation.recorded v1.0 (contracts/events/card.operation.recorded.schema.json), produced by
 * this module (CFL-158) and consumed by card-service (CFL-77): it fills the cardholder's operation history.
 *
 * <ul>
 *   <li>Never a PAN, CVV or OTP: the card is named by its cardId only.</li>
 *   <li>Empty fields are left out of the JSON (the schema refuses null, e.g. refusalCode of an approval).</li>
 *   <li>balanceAfterMinor is the AVAILABLE money of the account (balance − hold) after the decision, for
 *       approvals and refusals alike (agreed with card-service, P6, contract tag contracts-sprint-2). Left
 *       out when the account is unknown.</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CardOperationRecordedEvent(
        UUID eventId,
        String eventType,
        String schemaVersion,
        Instant occurredAt,
        UUID operationId,
        UUID transactionId,
        String type,
        UUID cardId,
        String status,
        RefusalCode refusalCode,
        Long amountMinor,
        String currency,
        String merchantId,
        Long balanceAfterMinor) {

    /** The routing key. */
    public static final String TYPE = "card.operation.recorded";

    public static final String SCHEMA_VERSION = "1.0";

    /** Exchange of the issuing bank's events (topic, durable), declared here by its producer. */
    public static final String EXCHANGE = "issuer";

    /** The operation type of a payment decision. */
    public static final String AUTHORIZATION = "AUTHORIZATION";

    /** The operation type of a cancelled payment, status ANNULEE (CFL-88). */
    public static final String REVERSAL = "REVERSAL";

    /** The operation type of money given back by a merchant (CFL-110): operationId = refundId. */
    public static final String REFUND = "REFUND";

    /** The only status of a REFUND, also for a partial one: each refund is its own line of the history. */
    public static final String REMBOURSEE = "REMBOURSEE";

    /** The operation type of a prepaid card credited by its owner (CFL-121): no transactionId, no merchantId. */
    public static final String TOPUP = "TOPUP";

    /** The only status of a TOPUP. Not an AuthorizationStatus: a top-up is not a payment. */
    public static final String CREDITEE = "CREDITEE";
}
