package com.cartati.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LuhnTest {

    @ParameterizedTest
    @ValueSource(strings = {"79927398713", "4111111111111111", "5555555555554444", "378282246310005"})
    void known_valid_numbers_pass(String number) {
        assertThat(Luhn.isValid(number)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"79927398710", "4111111111111112", "1234567812345678", "", "4111-1111", "abc"})
    void wrong_or_malformed_numbers_fail(String number) {
        assertThat(Luhn.isValid(number)).isFalse();
    }

    @Test
    void null_fails() {
        assertThat(Luhn.isValid(null)).isFalse();
    }

    @Test
    void check_digit_of_the_textbook_example() {
        assertThat(Luhn.checkDigit("7992739871")).isEqualTo(3);
    }

    @Test
    void check_digit_refuses_non_digits() {
        assertThatThrownBy(() -> Luhn.checkDigit("12a4")).isInstanceOf(IllegalArgumentException.class);
    }
}
