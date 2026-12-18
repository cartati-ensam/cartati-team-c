package com.cartati.issuer.authorization.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cartati.issuer.authorization.dto.CardUsageResponse;
import com.cartati.issuer.authorization.exception.UnauthenticatedException;
import com.cartati.issuer.authorization.service.CardUsageService;

/**
 * GET /api/issuer/cards/{cardId}/usage (CFL-156, ISS-05): what the card spent today and this month, for the
 * usage bars of the app. Through the gateway (route /api/issuer/cards/**), which sets X-User-Id.
 * 200, 401 no X-User-Id, 403 not the owner of the card, 404 unknown card.
 */
@RestController
@RequestMapping("/api/issuer/cards")
public class CardUsageController {

    private final CardUsageService usage;

    public CardUsageController(CardUsageService usage) {
        this.usage = usage;
    }

    @GetMapping("/{cardId}/usage")
    public CardUsageResponse usage(@PathVariable UUID cardId,
                                   @RequestHeader(name = AccountController.USER_ID, required = false) UUID userId) {
        if (userId == null) {
            throw new UnauthenticatedException();
        }
        return usage.find(cardId, userId);
    }
}
