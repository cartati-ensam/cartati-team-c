package com.cartati.issuer.authorization.messaging;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.issuer.authorization.domain.Account;
import com.cartati.issuer.authorization.domain.Authorization;
import com.cartati.issuer.authorization.domain.AuthorizationStatus;
import com.cartati.issuer.authorization.domain.CardSnapshot;
import com.cartati.issuer.authorization.domain.LedgerEntry;
import com.cartati.issuer.authorization.domain.OutboxEvent;
import com.cartati.issuer.authorization.domain.RefusalCode;
import com.cartati.issuer.authorization.domain.Topup;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;
import com.cartati.issuer.authorization.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Builds card.operation.recorded and writes it to outbox_events (CFL-158). It does NOT talk to RabbitMQ:
 * OutboxRelay does, later. MANDATORY: it must run inside the transaction of the decision, so the decision
 * and its event are saved together or not at all. Called outside a transaction, it fails at once instead of
 * losing the guarantee.
 */
@Component
public class CardOperationPublisher {

    private static final Logger log = LoggerFactory.getLogger(CardOperationPublisher.class);

    private final OutboxEventRepository outbox;
    private final AccountRepository accounts;
    private final CardSnapshotRepository cardSnapshots;
    private final ObjectMapper json;
    private final Clock clock;

    public CardOperationPublisher(OutboxEventRepository outbox, AccountRepository accounts,
                                  CardSnapshotRepository cardSnapshots, ObjectMapper json, Clock clock) {
        this.outbox = outbox;
        this.accounts = accounts;
        this.cardSnapshots = cardSnapshots;
        this.json = json;
        this.clock = clock;
    }

    /**
     * One event per FINAL decision of a payment (AUTORISEE or REFUSEE) on a card card-service knows.
     * Nothing for:
     * <ul>
     *   <li>OTP_REQUIRED: the payment is not decided yet;</li>
     *   <li>a refusal without card (CARTE_INCONNUE, card-service down): card-service could not tell
     *       which card it belongs to.</li>
     * </ul>
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void authorizationDecided(Authorization authorization) {
        AuthorizationStatus status = authorization.getStatus();
        if (status != AuthorizationStatus.AUTORISEE && status != AuthorizationStatus.REFUSEE) {
            return;
        }
        if (authorization.getCardId() == null) {
            return;
        }
        record(CardOperationRecordedEvent.AUTHORIZATION, authorization, availableAfter(authorization));
    }

    /**
     * A refusal because the account stayed locked by another payment (CFL-89). Its available money cannot be
     * read without waiting for that same lock again: balanceAfterMinor is left out (optional in the contract).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refusedAccountBusy(Authorization authorization) {
        if (authorization.getCardId() != null) {
            record(CardOperationRecordedEvent.AUTHORIZATION, authorization, null);
        }
    }

    /**
     * An approved payment was cancelled and its money released (CFL-88): REVERSAL / ANNULEE, with the amount of
     * the payment. Call it only then: a payment that reserved nothing has nothing to show as given back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void authorizationReversed(Authorization authorization) {
        record(CardOperationRecordedEvent.REVERSAL, authorization, availableAfter(authorization));
    }

    /**
     * Reserved money was given back without any reversal from the switch (CFL-159): the reservation expired, or the
     * merchant captured less. For the cardholder it is the same thing: REVERSAL / ANNULEE, with the amount given
     * back. Never a second event with the same operationId: a payment is released or reversed, not both.
     *
     * @param account the account of the payment, still locked by the transaction of the release
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reservationReleased(Authorization payment, LedgerEntry release, Account account) {
        save(new CardOperationRecordedEvent(
                UUID.randomUUID(), CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.SCHEMA_VERSION,
                release.getCreatedAt(), payment.getTransactionId(), payment.getTransactionId(),
                CardOperationRecordedEvent.REVERSAL, payment.getCardId(), AuthorizationStatus.ANNULEE.name(), null,
                release.getAmountCents(), payment.getCurrency(), payment.getMerchantId(),
                account.available().amountMinor()));
    }

    /**
     * A prepaid card was credited (CFL-121): TOPUP / CREDITEE, operationId = topupId, no transaction nor merchant.
     *
     * @param prepaid the credited account, still locked by the transaction of the top-up
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cardToppedUp(Topup topup, Account prepaid) {
        save(new CardOperationRecordedEvent(
                UUID.randomUUID(), CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.SCHEMA_VERSION,
                topup.getCreatedAt(), topup.getId(), null, CardOperationRecordedEvent.TOPUP, topup.getCardId(),
                CardOperationRecordedEvent.CREDITEE, null, topup.amount().amountMinor(),
                topup.amount().currencyCode(), null, prepaid.available().amountMinor()));
    }

    /**
     * A payment was given back, in full or in part (CFL-110): REFUND / REMBOURSEE, operationId = refundId, with
     * the amount of THIS refund.
     *
     * @param account the credited account, still locked by the transaction of the refund
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void paymentRefunded(Authorization payment, LedgerEntry refund, Account account) {
        save(new CardOperationRecordedEvent(
                UUID.randomUUID(), CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.SCHEMA_VERSION,
                refund.getCreatedAt(), refund.getOperationId(), payment.getTransactionId(),
                CardOperationRecordedEvent.REFUND, payment.getCardId(), CardOperationRecordedEvent.REMBOURSEE, null,
                refund.getAmountCents(), payment.getCurrency(), payment.getMerchantId(),
                account.available().amountMinor()));
    }

    private void record(String type, Authorization authorization, Long balanceAfterMinor) {
        AuthorizationStatus status = authorization.getStatus();
        RefusalCode refusalCode = status == AuthorizationStatus.REFUSEE ? authorization.getRefusalCode() : null;
        save(new CardOperationRecordedEvent(
                UUID.randomUUID(), CardOperationRecordedEvent.TYPE, CardOperationRecordedEvent.SCHEMA_VERSION,
                authorization.getUpdatedAt(),
                authorization.getTransactionId(),      // operationId = transactionId for AUTHORIZATION and REVERSAL
                authorization.getTransactionId(),
                type,
                authorization.getCardId(), status.name(), refusalCode,
                authorization.getAmountCents(), authorization.getCurrency(), authorization.getMerchantId(),
                balanceAfterMinor));
    }

    private void save(CardOperationRecordedEvent event) {
        Instant now = clock.instant();
        outbox.save(new OutboxEvent(event.eventId(), event.eventType(), toJson(event), now));
        log.info("Événement {} ajouté à l'outbox : type={} status={} eventId={}", event.eventType(), event.type(),
                event.status(), event.eventId());
    }

    /**
     * balanceAfterMinor (contract tag contracts-sprint-2): the AVAILABLE money of the account (balance − hold)
     * after the decision, the figure of the app's home screen. Not the balance: an authorization only
     * reserves (hold), the balance moves at the capture, so the history would show "−200 MAD" next to a
     * balance that did not move. Same value after a refusal: nothing was reserved.
     *
     * <p>Read under the account lock (SELECT ... FOR UPDATE), in the transaction of the decision: an approval
     * already holds this lock (decideUnderLock), so it waits for nothing; for a refusal, no other payment can
     * change the figure before this event is saved. Never read again after the commit.
     *
     * <p>The account: the one of the decision, else the one of the card (a refusal on an OTP or on the card is
     * saved without account). Null, so left out of the JSON, when it is unknown or holds another currency
     * than the payment (the figure would be in the wrong currency).
     */
    private Long availableAfter(Authorization authorization) {
        UUID accountId = authorization.getAccountId() != null
                ? authorization.getAccountId()
                : cardSnapshots.findById(authorization.getCardId()).map(CardSnapshot::getAccountId).orElse(null);
        if (accountId == null) {
            return null;
        }
        return accounts.findByIdForUpdate(accountId)
                .filter(account -> account.holds(authorization.getCurrency()))
                .map(account -> account.available().amountMinor())
                .orElse(null);
    }

    private String toJson(CardOperationRecordedEvent event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + event.eventType(), e);
        }
    }
}
