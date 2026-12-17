package com.cartati.card.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cartati.card.domain.CardHolder;
import com.cartati.card.exception.CardHolderAlreadyExistsException;
import com.cartati.card.exception.CardHolderNotFoundException;
import com.cartati.card.repository.CardHolderRepository;

@Service
public class CardHolderService {

    private final CardHolderRepository holders;
    private final Clock clock;

    public CardHolderService(CardHolderRepository holders, Clock clock) {
        this.holders = holders;
        this.clock = clock;
    }

    /** A user can be a cardholder only once (card_holders.user_id is UNIQUE). */
    @Transactional
    public CardHolder create(UUID userId) {
        if (holders.existsByUserId(userId)) {
            throw new CardHolderAlreadyExistsException(userId);
        }
        try {
            return holders.saveAndFlush(new CardHolder(userId, clock.instant()));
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

    @Transactional(readOnly = true)
    public CardHolder get(UUID id) {
        return holders.findById(id).orElseThrow(() -> new CardHolderNotFoundException(id));
    }
}
