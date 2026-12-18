package com.cartati.card.service;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.dto.CardHolderRow;
import com.cartati.card.dto.CardHolderStats;
import com.cartati.card.dto.CreateCardHolderRequest;
import com.cartati.card.dto.PageResponse;
import com.cartati.card.exception.CardHolderAlreadyExistsException;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.exception.InvalidQueryException;
import com.cartati.card.repository.CardHolderRepository;
import com.cartati.card.repository.CardRepository;

@Service
public class CardHolderService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_QUERY_LENGTH = 100;
    private static final Pattern LAST_FOUR_DIGITS = Pattern.compile("^[0-9]{4}$");
    /** A LIKE pattern that no masked number matches: used when the query is not 4 digits. */
    private static final String MATCH_NOTHING = "";
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final CardHolderRepository holders;
    private final CardRepository cards;
    private final AccessPolicy access;
    private final Clock clock;

    public CardHolderService(CardHolderRepository holders, CardRepository cards, AccessPolicy access, Clock clock) {
        this.holders = holders;
        this.cards = cards;
        this.access = access;
        this.clock = clock;
    }

    /** A user can be a cardholder only once (card_holders.user_id is UNIQUE). */
    @Transactional
    public CardHolder create(CreateCardHolderRequest request) {
        UUID userId = request.userId();
        if (holders.existsByUserId(userId)) {
            throw new CardHolderAlreadyExistsException(userId);
        }
        try {
            return holders.saveAndFlush(new CardHolder(userId, request.firstName().trim(),
                    request.lastName().trim(), request.phoneNumber(), clock.instant()));
        } catch (DataIntegrityViolationException e) {
            // two requests for the same user at the same time: the UNIQUE constraint decides
            throw new CardHolderAlreadyExistsException(userId);
        }
    }

    /** CRD-01: the cardholder of the logged-in user (X-User-Id). */
    @Transactional(readOnly = true)
    public CardHolder forUser(UUID userId) {
        return holders.findByUserId(userId).orElseThrow(() -> CardHolderNotFoundException.forUser(userId));
    }

    /** 404 if unknown, 403 if it is not the caller's record (unless AGENT or ADMIN). */
    @Transactional(readOnly = true)
    public CardHolder get(UUID id, CallerIdentity caller) {
        CardHolder holder = holders.findById(id).orElseThrow(() -> new CardHolderNotFoundException(id));
        access.checkHolder(holder, caller);
        return holder;
    }

    /**
     * The agent's client list (CFL-155), AGENT or ADMIN only, newest first. Without a query: everyone.
     * With one, a holder matches if any of these contains it (case ignored): "first last", "last first",
     * the phone number; and, for exactly 4 digits, the end of one of their masked card numbers.
     */
    @Transactional(readOnly = true)
    public PageResponse<CardHolderRow> search(String query, int page, int size, CallerIdentity caller) {
        access.requireStaff(caller);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidQueryException("page >= 0 et 1 <= size <= " + MAX_PAGE_SIZE);
        }
        String q = query == null ? "" : query.trim();
        if (q.length() > MAX_QUERY_LENGTH) {
            throw new InvalidQueryException("q : " + MAX_QUERY_LENGTH + " caractères au plus");
        }
        PageRequest pageable = PageRequest.of(page, size, NEWEST_FIRST);
        Page<CardHolder> result;
        if (q.isEmpty()) {
            result = holders.findAll(pageable);
        } else {
            String contains = "%" + escapeLike(q.toLowerCase(Locale.ROOT)) + "%";
            String pan = LAST_FOUR_DIGITS.matcher(q).matches() ? "%" + q : MATCH_NOTHING;
            result = holders.search(contains, contains, pan, pageable);
        }

        Map<UUID, List<Card>> cardsByHolder = result.isEmpty() ? Map.of()
                : cards.findByHolderIdInOrderByCreatedAtDesc(result.map(CardHolder::getId).getContent()).stream()
                        .collect(Collectors.groupingBy(Card::getHolderId));
        return PageResponse.of(result, h -> CardHolderRow.from(h, cardsByHolder.getOrDefault(h.getId(), List.of())));
    }

    /** The agent's dashboard counters (CFL-155), AGENT or ADMIN only. */
    @Transactional(readOnly = true)
    public CardHolderStats stats(CallerIdentity caller) {
        access.requireStaff(caller);
        Instant monthStart = YearMonth.now(clock.withZone(ZoneOffset.UTC)).atDay(1)
                .atStartOfDay().toInstant(ZoneOffset.UTC);
        return new CardHolderStats(holders.count(), holders.countByCreatedAtGreaterThanEqual(monthStart),
                cards.countByCreatedAtGreaterThanEqual(monthStart), cards.countByStatus(CardStatus.OPPOSED));
    }

    /** '!' is the escape character of the search query: a '%' or '_' typed by the agent is a plain character. */
    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
