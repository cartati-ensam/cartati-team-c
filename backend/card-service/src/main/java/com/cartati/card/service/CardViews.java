package com.cartati.card.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.ProductType;
import com.cartati.card.domain.VirtualCard;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.repository.VirtualCardRepository;

/** Builds the card answers: a virtual card also carries its rules (maximum amount, validity, single use). */
@Component
public class CardViews {

    private final VirtualCardRepository virtualCards;

    public CardViews(VirtualCardRepository virtualCards) {
        this.virtualCards = virtualCards;
    }

    public CardResponse of(Card card) {
        return of(List.of(card)).get(0);
    }

    /** One query for all the virtual cards of the list, none if there is no virtual card. */
    public List<CardResponse> of(List<Card> cards) {
        List<UUID> ids = cards.stream().filter(c -> c.getProductType() == ProductType.VIRTUAL).map(Card::getId).toList();
        Map<UUID, VirtualCard> rules = ids.isEmpty() ? Map.of() : virtualCards.findAllById(ids).stream()
                .collect(Collectors.toMap(VirtualCard::getCardId, Function.identity()));
        return cards.stream().map(card -> CardResponse.from(card, rules.get(card.getId()))).toList();
    }
}
