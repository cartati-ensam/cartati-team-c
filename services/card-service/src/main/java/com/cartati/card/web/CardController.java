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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    public CardController(CardService cards, CardControlService control) {
        this.cards = cards;
        this.control = control;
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

    /** Temporary block by the holder (lost card, doubt). Can be undone with /unblock. */
    @PostMapping("/{id}/block")
    public CardResponse block(@PathVariable UUID id,
                              @Valid @RequestBody(required = false) StatusChangeRequest request) {
        return CardResponse.from(control.changeStatus(id, CardStatus.BLOCKED, reason(request)));
    }

    @PostMapping("/{id}/unblock")
    public CardResponse unblock(@PathVariable UUID id,
                                @Valid @RequestBody(required = false) StatusChangeRequest request) {
        return CardResponse.from(control.changeStatus(id, CardStatus.ACTIVE, reason(request)));
    }

    /** Opposition (stolen card, fraud): FINAL, the card can never pay again. */
    @PostMapping("/{id}/oppose")
    public CardResponse oppose(@PathVariable UUID id,
                               @Valid @RequestBody(required = false) StatusChangeRequest request) {
        return CardResponse.from(control.changeStatus(id, CardStatus.OPPOSED, reason(request)));
    }

    @GetMapping("/{id}/limits")
    public CardLimitsResponse limits(@PathVariable UUID id) {
        return CardLimitsResponse.from(control.getLimits(id));
    }

    @PutMapping("/{id}/limits")
    public CardLimitsResponse changeLimits(@PathVariable UUID id, @Valid @RequestBody UpdateLimitsRequest request) {
        return CardLimitsResponse.from(
                control.changeLimits(id, request.dailyLimitMinor(), request.monthlyLimitMinor()));
    }

    private static String reason(StatusChangeRequest request) {
        return request == null ? null : request.reason();
    }
}
