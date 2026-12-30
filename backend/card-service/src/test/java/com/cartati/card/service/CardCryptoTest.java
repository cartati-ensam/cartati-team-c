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
    void derived_cvv_is_three_digits_stable_and_matches_its_hmac() {
        String cvv = crypto.derivedCvv(PAN, 12, 2029);

        assertThat(cvv).matches("[0-9]{3}");
        assertThat(crypto.derivedCvv(PAN, 12, 2029)).as("same card, same CVV: it never needs storing").isEqualTo(cvv);
        assertThat(crypto.cvvMatches(PAN, cvv, crypto.cvvHmac(PAN, cvv))).isTrue();
    }

    @Test
    void derived_cvv_depends_on_the_key_the_number_and_the_expiry() {
        CardCrypto otherKey = new CardCrypto(new CardProperties("497010", 3, KEY_1, KEY_1));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int month = 1; month <= 12; month++) {
            for (int year = 2027; year <= 2036; year++) {
                seen.add(crypto.derivedCvv(PAN, month, year));
            }
        }
        assertThat(seen).as("120 expiries give spread-out CVVs").hasSizeGreaterThan(90);
        assertThat(java.util.stream.IntStream.rangeClosed(1, 12)
                .filter(m -> !crypto.derivedCvv(PAN, m, 2029).equals(otherKey.derivedCvv(PAN, m, 2029))).count())
                .as("without the key, the CVV cannot be computed").isGreaterThan(8);
        assertThat(crypto.derivedCvv("4970109999999995", 12, 2029)).matches("[0-9]{3}");
    }

    @Test
    void the_random_cvv_of_an_old_card_is_found_again_with_the_key_only() {
        CardCrypto otherKey = new CardCrypto(new CardProperties("497010", 3, KEY_1, KEY_1));
        String derived = crypto.derivedCvv(PAN, 12, 2029);

        assertThat(crypto.cvvOf(PAN, 12, 2029, crypto.cvvHmac(PAN, derived))).contains(derived);
        for (String random : new String[] {"000", "007", "358", "999"}) {
            String stored = crypto.cvvHmac(PAN, random);
            assertThat(crypto.cvvOf(PAN, 12, 2029, stored)).contains(random);
            assertThat(otherKey.cvvOf(PAN, 12, 2029, stored)).as("another key finds nothing").isEmpty();
        }
    }

    @Test
    void a_short_key_is_refused_at_startup() {
        assertThatThrownBy(() -> new CardCrypto(new CardProperties("497010", 3, "c2hvcnQ=", KEY_2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CARD_PAN_KEY");
    }
}
