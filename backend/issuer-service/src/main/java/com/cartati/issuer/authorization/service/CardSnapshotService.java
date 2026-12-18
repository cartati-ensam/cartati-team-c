package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.Instant;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.cartati.issuer.authorization.exception.InvalidEventException;
import com.cartati.issuer.authorization.messaging.CardStatusChangedEvent;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;

/**
 * Applies card.status.changed to card_snapshots, the copy of the cards' LIMITS used by rule 3 (CFL-157).
 *
 * <pre>
 * ONE transaction:
 *   1. eventId into processed_events     already there -> DUPLICATE, nothing changes (RabbitMQ delivers at least once)
 *   2. upsert card_snapshots, only if this sequence is NEWER than the stored one
 *                                        same or older  -> OUTDATED, the newer limits stay (messages can come out of order)
 * </pre>
 *
 * The card's status is NOT kept: a blocked card is refused because card-service is asked live for every payment,
 * never because of this event.
 */
@Service
public class CardSnapshotService {

    private static final Pattern SCHEMA_VERSION = Pattern.compile("^1\\.[0-9]+$");

    /** What happened to one message. */
    public enum Outcome {
        /** The limits of the card are now those of this message. */
        APPLIED,
        /** This eventId was already processed: nothing changed. */
        DUPLICATE,
        /** A newer state of this card is already stored: nothing changed. */
        OUTDATED
    }

    private final CardSnapshotRepository snapshots;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public CardSnapshotService(CardSnapshotRepository snapshots, JdbcTemplate jdbc, TransactionTemplate transaction,
                               Clock clock) {
        this.snapshots = snapshots;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
    }

    /**
     * @throws InvalidEventException when the message breaks the event schema; nothing is written then
     */
    public Outcome apply(CardStatusChangedEvent event) {
        check(event);
        return transaction.execute(status -> {
            int fresh = jdbc.update("INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING",
                    event.eventId());
            if (fresh == 0) {
                return Outcome.DUPLICATE;
            }
            Instant now = clock.instant();
            int changed = snapshots.upsertIfNewer(event.cardId(), event.accountId(), event.dailyLimitMinor(),
                    event.monthlyLimitMinor(), event.maxBalanceMinor(), event.sequence(), now);
            return changed == 1 ? Outcome.APPLIED : Outcome.OUTDATED;
        });
    }

    /** The rules of card.status.changed.schema.json that matter here. Names the field, never its value. */
    private static void check(CardStatusChangedEvent event) {
        if (event == null) {
            throw new InvalidEventException("empty message");
        }
        require(event.eventId() != null, "eventId missing");
        require(CardStatusChangedEvent.TYPE.equals(event.eventType()), "eventType is not " + CardStatusChangedEvent.TYPE);
        require(event.schemaVersion() != null && SCHEMA_VERSION.matcher(event.schemaVersion()).matches(),
                "schemaVersion is not 1.x");
        require(event.cardId() != null, "cardId missing");
        require(event.accountId() != null, "accountId missing");
        require(event.sequence() != null && event.sequence() >= 0, "sequence missing or negative");
        require(event.dailyLimitMinor() != null && event.dailyLimitMinor() >= 0, "dailyLimitMinor missing or negative");
        require(event.monthlyLimitMinor() != null && event.monthlyLimitMinor() >= 0,
                "monthlyLimitMinor missing or negative");
        require(event.maxBalanceMinor() == null || event.maxBalanceMinor() >= 0, "maxBalanceMinor negative");
    }

    private static void require(boolean rule, String reason) {
        if (!rule) {
            throw new InvalidEventException(reason);
        }
    }
}
