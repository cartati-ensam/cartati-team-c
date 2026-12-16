package com.cartati.issuer.authorization.service;

/**
 * Draws the 6-digit one-time code of an online payment (CFL-81).
 *
 * An interface so that the tests can use a fixed, known code: the real code is never
 * written anywhere (not in the database, not in the logs), so a test could not guess it.
 */
@FunctionalInterface
public interface OtpCodeGenerator {

    /** 6 digits, leading zeros kept: "048213". Matches the contract pattern ^[0-9]{6}$. */
    String next();
}
