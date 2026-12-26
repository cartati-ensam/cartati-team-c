package com.cartati.card.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CardPropertiesTest {

    @Test
    void toStringNeverShowsTheKeys() {
        CardProperties properties = new CardProperties("123456", 3, "fake-pan-key", "fake-hmac-key");

        assertThat(properties.toString())
            .contains("123456")
            .doesNotContain("fake-pan-key", "fake-hmac-key");
    }
}
