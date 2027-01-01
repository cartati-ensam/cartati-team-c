package com.cartati.card.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.domain.CardHolder;
import com.cartati.card.domain.OperationType;
import com.cartati.card.dto.CardHolderResponse;
import com.cartati.card.dto.CardHolderRow;
import com.cartati.card.dto.CardHolderStats;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.CreateCardHolderRequest;
import com.cartati.card.dto.ECodeRequest;
import com.cartati.card.dto.ECodeStatusResponse;
import com.cartati.card.dto.OperationResponse;
import com.cartati.card.dto.PageResponse;
import com.cartati.card.service.CardDetailsService;
import com.cartati.card.service.CardHolderService;
import com.cartati.card.service.CardOperationService;
import com.cartati.card.service.CardService;
import com.cartati.card.service.CardViews;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cardholders")
public class CardHolderController {

    private final CardHolderService holders;
    private final CardService cards;
    private final CardOperationService operations;
    private final CardDetailsService details;
    private final CardViews views;

    public CardHolderController(CardHolderService holders, CardService cards, CardOperationService operations,
                                CardDetailsService details, CardViews views) {
        this.holders = holders;
        this.cards = cards;
        this.operations = operations;
        this.details = details;
        this.views = views;
    }

    /**
     * Called by the agent screen after POST /api/users. Reserved to AGENT and ADMIN by the gateway (CFL-59).
     * 409 if the user is already a cardholder.
     */
    @PostMapping
    public ResponseEntity<CardHolderResponse> create(@Valid @RequestBody CreateCardHolderRequest request) {
        CardHolder holder = holders.create(request);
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

    /**
     * CRD-07 (CFL-155): the agent's client list, newest first, AGENT or ADMIN only (403 otherwise).
     *
     * @param q a name ("first last" or "last first"), part of a phone number, or the last 4 digits of a card;
     *          empty or missing: every cardholder
     */
    /** CFL-167: whether the logged-in holder has an e-code yet, and whether it is locked. */
    @GetMapping("/me/ecode")
    public ECodeStatusResponse ecodeStatus(
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId) {
        return details.status(Caller.userId(userId));
    }

    /**
     * CFL-167: the logged-in holder chooses his e-code (6 digits), once. 204. 400 bad format or too simple,
     * 409 ECODE_ALREADY_SET (the agency resets it first).
     */
    @PutMapping("/me/ecode")
    public ResponseEntity<Void> createEcode(@RequestBody(required = false) ECodeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId) {
        details.create(Caller.userId(userId), request == null ? null : request.code());
        return ResponseEntity.noContent().build();
    }

    /** CFL-167: an AGENT or ADMIN resets a holder's e-code (forgotten or locked). 204, also with nothing to reset. */
    @DeleteMapping("/{id}/ecode")
    public ResponseEntity<Void> resetEcode(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        details.reset(id, Caller.from(userId, roles));
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public PageResponse<CardHolderRow> search(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return holders.search(q, page, size, Caller.from(userId, roles));
    }

    /** CRD-07 (CFL-155): the agent's dashboard counters, AGENT or ADMIN only. Literal path: wins over "/{id}". */
    @GetMapping("/stats")
    public CardHolderStats stats(@RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return holders.stats(Caller.from(userId, roles));
    }

    /** One cardholder: themself, or an AGENT or ADMIN (403 otherwise). */
    @GetMapping("/{id}")
    public CardHolderResponse get(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardHolderResponse.from(holders.get(id, Caller.from(userId, roles)));
    }

    /** The holder's cards, masked, newest first: themself, or an AGENT or ADMIN (403 otherwise). */
    @GetMapping("/{id}/cards")
    public List<CardResponse> cards(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return views.of(cards.listForHolder(id, Caller.from(userId, roles)));
    }

    /**
     * The holder's card history, newest first (CFL-77). The holder, or an AGENT or ADMIN (CFL-155):
     * 401 without X-User-Id, 403 for anyone else.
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
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return operations.history(id, Caller.from(userId, roles), cardId, type, month, page, size);
    }
}
