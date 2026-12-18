package com.cartati.issuer.authorization.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.issuer.authorization.domain.CardSnapshot;
import com.cartati.issuer.authorization.domain.DailySpend;
import com.cartati.issuer.authorization.dto.CardUsageResponse;
import com.cartati.issuer.authorization.exception.CardAccessDeniedException;
import com.cartati.issuer.authorization.exception.CardNotFoundException;
import com.cartati.issuer.authorization.repository.AccountRepository;
import com.cartati.issuer.authorization.repository.CardSnapshotRepository;
import com.cartati.issuer.authorization.repository.DailySpendRepository;

/**
 * What a card spent today and this month (CFL-156, ISS-05): the figures rule 3 compares with the limits,
 * from daily_spend (approved payments, UTC days, like AuthorizationService). Read-only.
 *
 * <pre>
 * unknown card (no card.status.changed received) -> 404
 * card on an account that is not the caller's    -> 403
 * else spent today, spent since the 1st of the month (0 when nothing was spent)
 * </pre>
 */
@Service
public class CardUsageService {

    private static final Logger log = LoggerFactory.getLogger(CardUsageService.class);

    private final CardSnapshotRepository cardSnapshots;
    private final AccountRepository accounts;
    private final DailySpendRepository dailySpend;
    private final Clock clock;

    public CardUsageService(CardSnapshotRepository cardSnapshots, AccountRepository accounts,
                            DailySpendRepository dailySpend, Clock clock) {
        this.cardSnapshots = cardSnapshots;
        this.accounts = accounts;
        this.dailySpend = dailySpend;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CardUsageResponse find(UUID cardId, UUID userId) {
        CardSnapshot card = cardSnapshots.findById(cardId).orElseThrow(CardNotFoundException::new);
        boolean owner = accounts.findById(card.getAccountId())
                .map(account -> account.isOwnedBy(userId))
                .orElse(false);
        if (!owner) {
            log.warn("Lecture refusée : la carte {} n'appartient pas à l'utilisateur", cardId);
            throw new CardAccessDeniedException();
        }

        LocalDate today = LocalDate.now(clock);
        long spentToday = dailySpend.findById(new DailySpend.Key(cardId, today))
                .map(DailySpend::getAmountCents)
                .orElse(0L);
        long spentThisMonth = dailySpend.sumBetween(cardId, today.withDayOfMonth(1), today);
        return new CardUsageResponse(cardId, spentToday, spentThisMonth);
    }
}
