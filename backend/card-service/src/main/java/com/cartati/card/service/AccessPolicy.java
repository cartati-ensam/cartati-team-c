package com.cartati.card.service;

import org.springframework.stereotype.Component;

import com.cartati.card.domain.Card;
import com.cartati.card.domain.CardHolder;
import com.cartati.card.exception.ForbiddenException;
import com.cartati.card.repository.CardHolderRepository;

/**
 * Who may read or change what (CFL-155).
 * <ul>
 *   <li>AGENT or ADMIN: any cardholder and any card.</li>
 *   <li>Anyone else: only their own cardholder record and its cards (holder.user_id = X-User-Id).</li>
 * </ul>
 * Refused: 403 FORBIDDEN. The caller of a check has already answered 404 for an unknown id.
 */
@Component
public class AccessPolicy {

    private final CardHolderRepository holders;

    public AccessPolicy(CardHolderRepository holders) {
        this.holders = holders;
    }

    public void checkHolder(CardHolder holder, CallerIdentity caller) {
        if (!caller.isStaff() && !holder.getUserId().equals(caller.userId())) {
            throw new ForbiddenException();
        }
    }

    public void checkCard(Card card, CallerIdentity caller) {
        if (caller.isStaff()) {
            return;
        }
        boolean owner = holders.findById(card.getHolderId())
                .map(holder -> holder.getUserId().equals(caller.userId()))
                .orElse(false);
        if (!owner) {
            throw new ForbiddenException();
        }
    }

    /**
     * Only the card's own holder, even for an AGENT or ADMIN: what lives on the holder's phone (the wallet, CFL-133)
     * is never done by staff on their behalf.
     */
    public void checkOwner(Card card, CallerIdentity caller) {
        boolean owner = holders.findById(card.getHolderId())
                .map(holder -> holder.getUserId().equals(caller.userId()))
                .orElse(false);
        if (!owner) {
            throw new ForbiddenException();
        }
    }

    public void requireStaff(CallerIdentity caller) {
        if (!caller.isStaff()) {
            throw new ForbiddenException();
        }
    }
}
