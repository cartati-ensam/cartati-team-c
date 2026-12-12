package com.cartati.card.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CardNumberGeneratorTest {

    private final CardNumberGenerator generator = new CardNumberGenerator();

    @Test
    void every_generated_number_has_our_bin_16_digits_and_passes_luhn() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            String pan = generator.generatePan("497010");
            assertThat(pan).hasSize(16).startsWith("497010").containsOnlyDigits();
            assertThat(Luhn.isValid(pan)).as("Luhn of a generated number").isTrue();
            seen.add(pan);
        }
        assertThat(seen).as("numbers are random").hasSizeGreaterThan(990);
    }

    @Test
    void cvv_is_three_digits() {
        for (int i = 0; i < 1_000; i++) {
            assertThat(generator.generateCvv()).matches("[0-9]{3}");
        }
    }

    @Test
    void mask_keeps_only_first_six_and_last_four_digits() {
        assertThat(CardNumberGenerator.mask("4970101234565678")).isEqualTo("497010******5678");
    }
}
