package com.cartati.issuer.authorization.support;

import com.cartati.issuer.authorization.service.OtpCodeGenerator;

/**
 * Replaces the random one-time code in tests: always the same, known code. The real code is
 * only hashed (never stored, never logged), so a test could not find it otherwise.
 */
public class FakeOtpCodeGenerator implements OtpCodeGenerator {

    public static final String CODE = "123456";

    @Override
    public String next() {
        return CODE;
    }
}
