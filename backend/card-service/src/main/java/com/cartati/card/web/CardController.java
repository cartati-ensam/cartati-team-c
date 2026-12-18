package com.cartati.card.web;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.dto.CardLimitsResponse;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.IssueCardRequest;
import com.cartati.card.dto.IssuedCardResponse;
import com.cartati.card.dto.StatusChangeRequest;
import com.cartati.card.dto.UpdateLimitsRequest;
import com.cartati.card.service.CardControlService;
import com.cartati.card.service.CardService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cards")
public class CardController {

    private final CardService cards;
    private final CardControlService control;
    private final LimitsProperties limitsProperties;

    public CardController(CardService cards, CardControlService control, LimitsProperties limitsProperties) {
        this.cards = cards;
        this.control = control;
        this.limitsProperties = limitsProperties;
    }

    /** Issues a card. The only response that contains the full number and the CVV: no cache anywhere. */
    @PostMapping
    public ResponseEntity<IssuedCardResponse> issue(@Valid @RequestBody IssueCardRequest request) {
        IssuedCardResponse issued = cards.issue(request.holderId(), request.accountId());
        return ResponseEntity.created(URI.create("/api/cards/" + issued.card().id()))
                .cacheControl(CacheControl.noStore())
                .body(issued);
    }

    /** One card, masked. Only its holder, or an AGENT or ADMIN (403 otherwise). */
    @GetMapping("/{id}")
    public CardResponse get(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardResponse.from(cards.get(id, Caller.from(userId, roles)));
    }

    /** Temporary block by the holder (lost card, doubt). Can be undone with /unblock. */
    @PostMapping("/{id}/block")
    public CardResponse block(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardResponse.from(control.changeStatus(id, CardStatus.BLOCKED, reason(request),
                Caller.from(userId, roles)));
    }

    @PostMapping("/{id}/unblock")
    public CardResponse unblock(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardResponse.from(control.changeStatus(id, CardStatus.ACTIVE, reason(request),
                Caller.from(userId, roles)));
    }

    /** Opposition (stolen card, fraud): FINAL, the card can never pay again. */
    @PostMapping("/{id}/oppose")
    public CardResponse oppose(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardResponse.from(control.changeStatus(id, CardStatus.OPPOSED, reason(request),
                Caller.from(userId, roles)));
    }

    /** The card's limits and the bounds the holder may choose between. */
    @GetMapping("/{id}/limits")
    public CardLimitsResponse limits(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardLimitsResponse.from(control.getLimits(id, Caller.from(userId, roles)), limitsProperties);
    }

    /** 400 VALIDATION_ERROR outside the bounds, 400 LIMITS_INVALID if daily is above monthly. */
    @PutMapping("/{id}/limits")
    public CardLimitsResponse changeLimits(@PathVariable UUID id, @Valid @RequestBody UpdateLimitsRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return CardLimitsResponse.from(control.changeLimits(id, request.dailyLimitMinor(),
                request.monthlyLimitMinor(), Caller.from(userId, roles)), limitsProperties);
    }

    private static String reason(StatusChangeRequest request) {
        return request == null ? null : request.reason();
    }
}
