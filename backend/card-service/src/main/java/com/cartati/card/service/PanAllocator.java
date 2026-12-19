package com.cartati.card.service;

import org.springframework.stereotype.Component;

import com.cartati.card.repository.CardRepository;

/**
 * Picks a card number nobody has yet, on a given BIN. Shared by the classic card and the virtual card.
 * The clear number it returns is never stored or logged by this class.
 */
@Component
public class PanAllocator {

    private static final int MAX_NUMBER_ATTEMPTS = 5;

    private final CardRepository cards;
    private final CardNumberGenerator generator;
    private final CardCrypto crypto;

    public PanAllocator(CardRepository cards, CardNumberGenerator generator, CardCrypto crypto) {
        this.cards = cards;
        this.generator = generator;
        this.crypto = crypto;
    }

    /** A random number can collide with an existing card: try again (pan_hash is UNIQUE anyway). */
    public String newUniquePan(String bin) {
        for (int attempt = 0; attempt < MAX_NUMBER_ATTEMPTS; attempt++) {
            String pan = generator.generatePan(bin);
            if (!cards.existsByPanHash(crypto.panHash(pan))) {
                return pan;
            }
        }
        throw new IllegalStateException("could not generate a free card number");
    }
}
