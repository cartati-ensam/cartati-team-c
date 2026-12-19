package com.cartati.card.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.CardTransaction;
import com.cartati.card.domain.OperationStatus;
import com.cartati.card.domain.OperationType;
import com.cartati.card.dto.OperationDetailResponse;
import com.cartati.card.dto.OperationResponse;
import com.cartati.card.dto.PageResponse;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.exception.CardNotFoundException;
import com.cartati.card.exception.InvalidEventException;
import com.cartati.card.exception.InvalidQueryException;
import com.cartati.card.exception.OperationNotFoundException;
import com.cartati.card.messaging.CardOperationRecordedEvent;
import com.cartati.card.repository.CardHolderRepository;
import com.cartati.card.repository.CardRepository;
import com.cartati.card.repository.CardTransactionRepository;

/**
 * The card history (CFL-77): written from the event card.operation.recorded, read by the cardholder app.
 *
 * <p>Writing is idempotent twice over: the eventId goes into processed_events and the line into
 * card_transactions, both with "ON CONFLICT DO NOTHING", in ONE transaction. A message delivered twice, or
 * the same operation sent again under a new eventId, leaves exactly one line.
 *
 * <p>Virtual cards (CFL-128): an accepted authorization also marks the virtual card as used (used_at).
 *
 * <p>Reading: a cardholder sees only their own history; an AGENT or ADMIN sees any (CFL-155, {@link AccessPolicy}).
 * The caller comes from X-User-Id and X-User-Roles, set by the gateway from the JWT.
 */
@Service
public class CardOperationService {

    private static final Logger log = LoggerFactory.getLogger(CardOperationService.class);
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Instant NO_START = Instant.EPOCH;
    private static final Instant NO_END = Instant.parse("9999-12-31T00:00:00Z");
    private static final int MAX_PAGE_SIZE = 100;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("operationId"));

    private final CardTransactionRepository transactions;
    private final CardRepository cards;
    private final CardHolderRepository holders;
    private final JdbcTemplate jdbc;
    private final AccessPolicy access;

    public CardOperationService(CardTransactionRepository transactions, CardRepository cards,
                                CardHolderRepository holders, JdbcTemplate jdbc, AccessPolicy access) {
        this.transactions = transactions;
        this.cards = cards;
        this.holders = holders;
        this.jdbc = jdbc;
        this.access = access;
    }

    // ── writing (consumer of card.operation.recorded) ─────────────────────────

    /**
     * Records one event. Runs in one transaction, committed before the listener acknowledges the message.
     *
     * @return true if a new line was added, false for a duplicate
     * @throws InvalidEventException if the event breaks the contract or names an unknown card
     */
    @Transactional
    public boolean record(CardOperationRecordedEvent event) {
        validate(event);
        if (!cards.existsById(event.cardId())) {
            throw new InvalidEventException("unknown card " + event.cardId());
        }
        int fresh = jdbc.update("INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING",
                event.eventId());
        if (fresh == 0) {
            log.info("Événement déjà traité, ignoré : {} eventId={}", event.eventType(), event.eventId());
            return false;
        }
        int inserted = jdbc.update("""
                INSERT INTO card_transactions (operation_id, type, transaction_id, card_id, amount_cents, currency,
                                               status, refusal_code, merchant_id, balance_after_cents, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (operation_id, type) DO NOTHING
                """,
                event.operationId(), event.type().name(), event.transactionId(), event.cardId(),
                event.amountMinor(), event.currency(), event.status().name(), event.refusalCode(),
                event.merchantId(), event.balanceAfterMinor(), Timestamp.from(event.occurredAt()));
        markVirtualCardUsed(event);
        log.info("Opération {} {} {} enregistrée sur la carte {} (eventId={}, nouvelle={})", event.type(),
                event.status(), event.operationId(), event.cardId(), event.eventId(), inserted == 1);
        return inserted == 1;
    }

    /**
     * CFL-128: the first accepted payment of a virtual card sets virtual_cards.used_at (in the same transaction
     * as the history line). A single-use card then answers VIRTUAL_ALREADY_USED. "used_at IS NULL" keeps the
     * first date; on a non-virtual card the UPDATE matches no row. Never reset by a reversal or a refund.
     */
    private void markVirtualCardUsed(CardOperationRecordedEvent event) {
        if (event.type() != OperationType.AUTHORIZATION || event.status() != OperationStatus.AUTORISEE) {
            return;
        }
        int marked = jdbc.update("UPDATE virtual_cards SET used_at = ? WHERE card_id = ? AND used_at IS NULL",
                Timestamp.from(event.occurredAt()), event.cardId());
        if (marked == 1) {
            log.info("Carte virtuelle {} utilisée (transactionId={})", event.cardId(), event.transactionId());
        }
    }

    private static void validate(CardOperationRecordedEvent e) {
        if (!CardOperationRecordedEvent.TYPE.equals(e.eventType())) {
            throw new InvalidEventException("unexpected eventType " + e.eventType());
        }
        if (e.eventId() == null || e.operationId() == null || e.cardId() == null || e.type() == null
                || e.status() == null || e.occurredAt() == null || e.amountMinor() == null) {
            throw new InvalidEventException("missing required field in event " + e.eventId());
        }
        if (e.amountMinor() <= 0) {
            throw new InvalidEventException("amountMinor must be positive in event " + e.eventId());
        }
        if (e.currency() == null || !CURRENCY.matcher(e.currency()).matches()) {
            throw new InvalidEventException("bad currency in event " + e.eventId());
        }
        if (!e.status().allowedFor(e.type())) {
            throw new InvalidEventException("status " + e.status() + " not allowed for " + e.type());
        }
        if ((e.refusalCode() != null) != (e.status() == OperationStatus.REFUSEE)) {
            throw new InvalidEventException("refusalCode only and always when REFUSEE, event " + e.eventId());
        }
    }

    // ── reading (cardholder app) ──────────────────────────────────────────────

    /**
     * History of a cardholder, newest first.
     *
     * @param cardId only this card (must belong to the holder), or null for all their cards
     * @param type   only this type, or null for all
     * @param month  "YYYY-MM" (UTC), or null for all
     */
    @Transactional(readOnly = true)
    public PageResponse<OperationResponse> history(UUID holderId, CallerIdentity caller, UUID cardId,
                                                   OperationType type, String month, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidQueryException("page >= 0 et 1 <= size <= " + MAX_PAGE_SIZE);
        }
        CardHolder holder = holders.findById(holderId).orElseThrow(() -> new CardHolderNotFoundException(holderId));
        access.checkHolder(holder, caller);

        Map<UUID, Card> holderCards = cards.findByHolderIdOrderByCreatedAtDesc(holderId).stream()
                .collect(Collectors.toMap(Card::getId, Function.identity()));
        Set<UUID> cardIds = holderCards.keySet();
        if (cardId != null) {
            if (!holderCards.containsKey(cardId)) {
                throw new CardNotFoundException(cardId);
            }
            cardIds = Set.of(cardId);
        }
        if (cardIds.isEmpty()) {
            return new PageResponse<>(List.of(), page, size, 0, 0);
        }
        Set<OperationType> types = type == null ? EnumSet.allOf(OperationType.class) : EnumSet.of(type);
        Instant from = NO_START;
        Instant to = NO_END;
        if (month != null && !month.isBlank()) {
            YearMonth ym = parseMonth(month);
            from = ym.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
            to = ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        }
        Page<CardTransaction> result = transactions.history(cardIds, types, from, to,
                PageRequest.of(page, size, NEWEST_FIRST));
        return PageResponse.of(result, t -> OperationResponse.from(t, holderCards.get(t.getCardId()).getPanMasked()));
    }

    /**
     * One operation and the other lines of the same payment.
     *
     * @param type which line when several share the operationId (a payment and its reversal), or null for the
     *             first one recorded
     */
    @Transactional(readOnly = true)
    public OperationDetailResponse detail(UUID operationId, OperationType type, CallerIdentity caller) {
        CardTransaction operation = transactions.findByOperationIdOrderByOccurredAtAsc(operationId).stream()
                .filter(t -> type == null || t.getType() == type)
                .findFirst()
                .orElseThrow(() -> new OperationNotFoundException(operationId));
        Card card = cards.findById(operation.getCardId())
                .orElseThrow(() -> new OperationNotFoundException(operationId));
        CardHolder holder = holders.findById(card.getHolderId())
                .orElseThrow(() -> new OperationNotFoundException(operationId));
        access.checkHolder(holder, caller);

        List<OperationResponse> related = operation.getTransactionId() == null ? List.of()
                : transactions.findByTransactionIdOrderByOccurredAtAsc(operation.getTransactionId()).stream()
                        .filter(t -> !(t.getOperationId().equals(operation.getOperationId())
                                && t.getType() == operation.getType()))
                        .sorted(Comparator.comparing(CardTransaction::getOccurredAt))
                        .map(t -> OperationResponse.from(t, card.getPanMasked()))
                        .toList();
        return new OperationDetailResponse(OperationResponse.from(operation, card.getPanMasked()), related);
    }

    private static YearMonth parseMonth(String month) {
        try {
            return YearMonth.parse(month);
        } catch (RuntimeException e) {
            throw new InvalidQueryException("month doit être au format YYYY-MM");
        }
    }
}
