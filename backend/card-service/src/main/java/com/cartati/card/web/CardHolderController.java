package com.cartati.card.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.OperationType;
import com.cartati.card.dto.CardHolderResponse;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.CreateCardHolderRequest;
import com.cartati.card.dto.OperationResponse;
import com.cartati.card.dto.PageResponse;
import com.cartati.card.service.CardHolderService;
import com.cartati.card.service.CardOperationService;
import com.cartati.card.service.CardService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cardholders")
public class CardHolderController {

    private final CardHolderService holders;
    private final CardService cards;
    private final CardOperationService operations;

    public CardHolderController(CardHolderService holders, CardService cards, CardOperationService operations) {
        this.holders = holders;
        this.cards = cards;
        this.operations = operations;
    }

    @PostMapping
    public ResponseEntity<CardHolderResponse> create(@Valid @RequestBody CreateCardHolderRequest request) {
        CardHolder holder = holders.create(request.userId());
        return ResponseEntity.created(URI.create("/api/cardholders/" + holder.getId()))
                .body(CardHolderResponse.from(holder));
    }

    /**
     * CRD-01 (CFL-76): the cardholder of the logged-in user. The app knows only the userId of its JWT; this is how
     * it finds its cardholder, then its cards. 401 without X-User-Id, 404 if the user is not a cardholder.
     * Declared before "/{id}": Spring prefers the literal path anyway.
     */
    @GetMapping("/me")
    public CardHolderResponse me(@RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId) {
        return CardHolderResponse.from(holders.forUser(Caller.userId(userId)));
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

    /**
     * The holder's card history, newest first (CFL-77). Only the holder may read it: X-User-Id must be their
     * user_id (401 without it, 403 for someone else).
     *
     * @param cardId only this card; type AUTHORIZATION, REVERSAL, REFUND or TOPUP; month YYYY-MM (UTC)
     */
    @GetMapping("/{id}/operations")
    public PageResponse<OperationResponse> operations(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID cardId,
            @RequestParam(required = false) OperationType type,
            @RequestParam(required = false) String month,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId) {
        return operations.history(id, Caller.userId(userId), cardId, type, month, page, size);
    }
}
