package com.cartati.card.web;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.IssueCardRequest;
import com.cartati.card.dto.IssuedCardResponse;
import com.cartati.card.service.CardService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cards")
public class CardController {

    private final CardService cards;

    public CardController(CardService cards) {
        this.cards = cards;
    }

    /** Issues a card. The only response that contains the full number and the CVV: no cache anywhere. */
    @PostMapping
    public ResponseEntity<IssuedCardResponse> issue(@Valid @RequestBody IssueCardRequest request) {
        IssuedCardResponse issued = cards.issue(request.holderId(), request.accountId());
        return ResponseEntity.created(URI.create("/api/cards/" + issued.card().id()))
                .cacheControl(CacheControl.noStore())
                .body(issued);
    }

    @GetMapping("/{id}")
    public CardResponse get(@PathVariable UUID id) {
        return CardResponse.from(cards.get(id));
    }
}
