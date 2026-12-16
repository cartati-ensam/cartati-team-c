package com.cartati.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.cartati.card.config.CardProperties;

class CardCryptoTest {

    private static final String KEY_1 = "q0k3Yb8M4o0yUqQm8u3p6Xz2wN7cR1vT9sLhE5aKjDg=";
    private static final String KEY_2 = "Zx4c8Vb2Nm6Qw1Er5Ty9Ui3Op7As0Df4Gh8Jk2Lz6Xc=";
    private static final String PAN = "4970101234565678";

    private final CardCrypto crypto = new CardCrypto(new CardProperties("497010", 3, KEY_1, KEY_2));

    @Test
    void encryption_round_trips_and_hides_the_number() {
        byte[] stored = crypto.encryptPan(PAN);

        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(PAN);
        assertThat(crypto.decryptPan(stored)).isEqualTo(PAN);
    }

    @Test
    void the_same_number_encrypts_differently_each_time() {
        assertThat(crypto.encryptPan(PAN)).isNotEqualTo(crypto.encryptPan(PAN));
    }

    @Test
    void pan_hash_is_stable_hex_and_depends_on_the_key() {
        CardCrypto otherKey = new CardCrypto(new CardProperties("497010", 3, KEY_1, KEY_1));

        assertThat(crypto.panHash(PAN)).matches("[0-9a-f]{64}").isEqualTo(crypto.panHash(PAN));
        assertThat(otherKey.panHash(PAN)).isNotEqualTo(crypto.panHash(PAN));
    }

    @Test
    void cvv_hmac_is_bound_to_the_card() {
        assertThat(crypto.cvvHmac(PAN, "123")).isNotEqualTo(crypto.cvvHmac("4970109999995678", "123"));
        assertThat(crypto.cvvHmac(PAN, "123")).isNotEqualTo(crypto.cvvHmac(PAN, "124"));
    }

    @Test
    void a_short_key_is_refused_at_startup() {
        assertThatThrownBy(() -> new CardCrypto(new CardProperties("497010", 3, "c2hvcnQ=", KEY_2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CARD_PAN_KEY");
    }
}
