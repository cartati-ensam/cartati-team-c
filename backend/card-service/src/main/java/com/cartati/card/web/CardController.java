package com.cartati.card.web;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.card.config.LimitsProperties;
import com.cartati.card.dto.AddToWalletRequest;
import com.cartati.card.domain.CardStatus;
import com.cartati.card.dto.CardDetailsResponse;
import com.cartati.card.dto.CardLimitsResponse;
import com.cartati.card.dto.CardResponse;
import com.cartati.card.dto.ClosePrepaidCardRequest;
import com.cartati.card.dto.CreateVirtualCardRequest;
import com.cartati.card.dto.ECodeRequest;
import com.cartati.card.dto.IssueCardRequest;
import com.cartati.card.dto.IssuedCardResponse;
import com.cartati.card.dto.PrepaidClosureResponse;
import com.cartati.card.dto.StatusChangeRequest;
import com.cartati.card.dto.UpdateLimitsRequest;
import com.cartati.card.dto.VirtualCardResponse;
import com.cartati.card.dto.WalletResponse;
import com.cartati.card.exception.VirtualCardRefusedException;
import com.cartati.card.service.CallerIdentity;
import com.cartati.card.service.CardControlService;
import com.cartati.card.service.CardDetailsService;
import com.cartati.card.service.CardService;
import com.cartati.card.service.CardViews;
import com.cartati.card.service.PrepaidClosureService;
import com.cartati.card.service.VirtualCardService;
import com.cartati.card.service.WalletService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/cards")
public class CardController {

    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final CardService cards;
    private final CardControlService control;
    private final VirtualCardService virtualCards;
    private final LimitsProperties limitsProperties;
    private final WalletService wallet;
    private final PrepaidClosureService prepaidClosure;
    private final CardDetailsService details;
    private final CardViews views;

    @SuppressWarnings("java:S107")
    public CardController(CardService cards, CardControlService control, VirtualCardService virtualCards,
                          LimitsProperties limitsProperties, WalletService wallet,
                          PrepaidClosureService prepaidClosure, CardDetailsService details,
                          CardViews views) {
        this.cards = cards;
        this.control = control;
        this.virtualCards = virtualCards;
        this.limitsProperties = limitsProperties;
        this.wallet = wallet;
        this.prepaidClosure = prepaidClosure;
        this.details = details;
        this.views = views;
    }

    /**
     * Issues a CLASSIC or PREPAID card (CFL-120). The only response that can contain the full number and the CVV:
     * no cache anywhere. Issued by an AGENT or ADMIN (X-User-Roles): masked card only, staff never sees them.
     */
    @PostMapping
    public ResponseEntity<IssuedCardResponse> issue(@Valid @RequestBody IssueCardRequest request,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        IssuedCardResponse issued = cards.issue(request);
        boolean staff = new CallerIdentity(null, Caller.roles(roles)).isStaff();
        return ResponseEntity.created(URI.create("/api/cards/" + issued.card().id()))
                .cacheControl(CacheControl.noStore())
                .body(staff ? issued.withoutSecrets() : issued);
    }

    /**
     * Temporary virtual card (CFL-126), from one of the caller's cards (or any card for an AGENT or ADMIN).
     * 201 with the full number and CVV, once. The same Idempotency-Key again: 200, the same card, without
     * them. No cache anywhere.
     */
    @PostMapping("/virtual")
    public ResponseEntity<VirtualCardResponse> createVirtual(@Valid @RequestBody CreateVirtualCardRequest request,
            @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        VirtualCardService.Creation creation = virtualCards.create(request, idempotencyKey(idempotencyKey),
                Caller.from(userId, roles));
        ResponseEntity.BodyBuilder response = creation.created()
                ? ResponseEntity.created(URI.create("/api/cards/" + creation.body().card().id()))
                : ResponseEntity.ok();
        return response.cacheControl(CacheControl.noStore()).body(creation.body());
    }

    /** One card, masked. Only its holder, or an AGENT or ADMIN (403 otherwise). */
    @GetMapping("/{id}")
    public CardResponse get(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return views.of(cards.get(id, Caller.from(userId, roles)));
    }

    /** Temporary block by the holder (lost card, doubt). Can be undone with /unblock. */
    @PostMapping("/{id}/block")
    public CardResponse block(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return views.of(control.changeStatus(id, CardStatus.BLOCKED, reason(request),
                Caller.from(userId, roles)));
    }

    @PostMapping("/{id}/unblock")
    public CardResponse unblock(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return views.of(control.changeStatus(id, CardStatus.ACTIVE, reason(request),
                Caller.from(userId, roles)));
    }

    /** Opposition (stolen card, fraud): FINAL, the card can never pay again. */
    @PostMapping("/{id}/oppose")
    public CardResponse oppose(@PathVariable UUID id,
            @Valid @RequestBody(required = false) StatusChangeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        return views.of(control.changeStatus(id, CardStatus.OPPOSED, reason(request),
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

    /**
     * Adds the card to the holder's phone (CFL-133): 201 with the token the QR codes carry. Only the holder.
     * 400 virtual card or bad deviceId, 409 CARD_NOT_ACTIVE, 503 TOKEN_SERVICE_UNAVAILABLE.
     */
    @PostMapping("/{id}/wallet")
    public ResponseEntity<WalletResponse> addToWallet(@PathVariable UUID id, @Valid @RequestBody AddToWalletRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        WalletResponse body = wallet.add(id, request.deviceId(), Caller.from(userId, roles));
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(body);
    }

    /** Removes the card from the wallet: the token is revoked. 204, also when it was not in the wallet. */
    @DeleteMapping("/{id}/wallet")
    public ResponseEntity<Void> removeFromWallet(@PathVariable UUID id,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        wallet.remove(id, Caller.from(userId, roles));
        return ResponseEntity.noContent().build();
    }

    /**
     * Closes a PREPAID card and pays out its balance (CFL-123): to a current account (targetAccountId), or in cash
     * at the counter (no body). AGENT or ADMIN only. The bank first, the card after: refused by the bank (409
     * HOLD_PENDING: a payment not captured yet) or no answer (503), the card stays usable. Idempotent.
     */
    @PostMapping("/{id}/close")
    public PrepaidClosureResponse closePrepaid(@PathVariable UUID id,
            @RequestBody(required = false) ClosePrepaidCardRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        UUID target = request == null ? null : request.targetAccountId();
        return PrepaidClosureResponse.from(prepaidClosure.close(id, target, Caller.from(userId, roles)));
    }

    /**
     * CFL-167: the full details of the card (number, expiry, CVV), for its own holder only, after his e-code.
     * A POST, so the e-code travels in the body, never in a URL or a log. No cache anywhere.
     * 403 not the holder (staff included), 409 CARD_NOT_ACTIVE / ECODE_NOT_SET, 422 ECODE_INVALID, 423 ECODE_LOCKED.
     */
    @PostMapping("/{id}/details")
    public ResponseEntity<CardDetailsResponse> details(@PathVariable UUID id,
            @RequestBody(required = false) ECodeRequest request,
            @RequestHeader(name = Caller.USER_ID_HEADER, required = false) String userId,
            @RequestHeader(name = Caller.ROLES_HEADER, required = false) String roles) {
        String code = request == null ? "" : request.codeOrEmpty();
        CardDetailsResponse body = details.reveal(id, code, Caller.from(userId, roles));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static UUID idempotencyKey(String header) {
        if (header == null || header.isBlank()) {
            throw VirtualCardRefusedException.missingIdempotencyKey();
        }
        try {
            return UUID.fromString(header.trim());
        } catch (IllegalArgumentException e) {
            throw VirtualCardRefusedException.missingIdempotencyKey();
        }
    }

    private static String reason(StatusChangeRequest request) {
        return request == null ? null : request.reason();
    }
}
