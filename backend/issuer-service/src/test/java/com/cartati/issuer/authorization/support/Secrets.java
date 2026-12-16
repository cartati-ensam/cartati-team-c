package com.cartati.issuer.authorization.support;

/**
 * How the tests look for a short secret (CVV "987", OTP "123456") in a log, a span or an answer.
 *
 * A plain "contains" gives false alarms: the texts are full of random ids and numbers that hold
 * the same digits by chance (transactionId …57d55987a42f, object @1a987c, time 10:00:33.987Z).
 * Such a test fails about once in a hundred runs, in the CI too, without any real leak.
 *
 * A real leak always shows the secret as a separate word: cvv=987, "otp":"123456", [987].
 * So the pattern looks for the value with no letter nor digit right before or after it.
 * Long secrets (the 16-digit PAN) never appear by chance: a plain doesNotContain is enough.
 *
 * Use: assertThat(text).doesNotContainPattern(Secrets.alone(CVV));
 */
public final class Secrets {

    private Secrets() {
    }

    /** A regular expression matching the value only as a separate word. */
    public static String alone(String value) {
        return "(?<![0-9A-Za-z])" + java.util.regex.Pattern.quote(value) + "(?![0-9A-Za-z])";
    }
}
