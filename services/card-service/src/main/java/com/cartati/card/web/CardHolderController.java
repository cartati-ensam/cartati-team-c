package com.cartati.card.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.domain.CardHolder;
import com.cartati.card.dto.CardHolderResponse;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.CreateCardHolderRequest;
import com.cartati.card.service.CardHolderService;
import com.cartati.card.service.CardService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cardholders")
public class CardHolderController {

    private final CardHolderService holders;
    private final CardService cards;

    public CardHolderController(CardHolderService holders, CardService cards) {
        this.holders = holders;
        this.cards = cards;
    }

    @PostMapping
    public ResponseEntity<CardHolderResponse> create(@Valid @RequestBody CreateCardHolderRequest request) {
        CardHolder holder = holders.create(request.userId());
        return ResponseEntity.created(URI.create("/api/cardholders/" + holder.getId()))
                .body(CardHolderResponse.from(holder));
    }

    @GetMapping("/{id}")
    public CardHolderResponse get(@PathVariable UUID id) {
        return CardHolderResponse.from(holders.get(id));
    }

    /** The holder's cards, masked. */
    @GetMapping("/{id}/cards")
    public List<CardResponse> cards(@PathVariable UUID id) {
        return cards.listForHolder(id).stream().map(CardResponse::from).toList();
    }
}
