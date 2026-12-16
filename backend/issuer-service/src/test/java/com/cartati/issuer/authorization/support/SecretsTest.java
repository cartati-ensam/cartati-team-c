package com.cartati.issuer.authorization.support;

import static com.cartati.issuer.authorization.support.Secrets.alone;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The search for a short secret must still find every real leak, and stop failing on
 * random ids and numbers that hold the same digits by chance.
 */
class SecretsTest {

    @Test
    void a_real_leak_is_always_found() {
        assertThat("Received cvv=987").containsPattern(alone("987"));
        assertThat("{\"otp\":\"123456\"}").containsPattern(alone("123456"));
        assertThat("Request[pan=497010******1234, cvv=987]").containsPattern(alone("987"));
        assertThat("[987]").containsPattern(alone("987"));
        assertThat("987").containsPattern(alone("987"));
        assertThat("otp 123456 refused").containsPattern(alone("123456"));
    }

    @Test
    void the_same_digits_inside_an_id_or_a_number_are_not_a_leak() {
        assertThat("txn=3e58f292-c44e-4235-a73f-57d55987a42f").doesNotContainPattern(alone("987"));
        assertThat("SessionImpl(1198756070)").doesNotContainPattern(alone("987"));
        assertThat("PgConnection@1a987c").doesNotContainPattern(alone("987"));
        assertThat("2027-02-14T10:00:33.987Z").doesNotContainPattern(alone("987"));
        assertThat("traceId=4bf92f3577b34da6a123456ce929d0e0").doesNotContainPattern(alone("123456"));
        assertThat("duration=1234567ms").doesNotContainPattern(alone("123456"));
    }
}
