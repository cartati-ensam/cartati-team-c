package com.cartati.issuer.authorization.support;

import java.time.LocalDate;
import java.time.ZoneOffset;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Beans shared by the decision tests (@Import(TestBeans.class)):
 * "today" fixed at 2027-02-14 10:00 UTC (a clock the test can move forward),
 * the fake card-service and a known one-time code.
 * Same configuration in every test class, so Spring reuses one context.
 */
@TestConfiguration
public class TestBeans {

    public static final LocalDate TODAY = LocalDate.of(2027, 2, 14);

    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC));
    }

    @Bean
    @Primary
    FakeCardService fakeCardService() {
        return new FakeCardService();
    }

    @Bean
    @Primary
    FakeOtpCodeGenerator fakeOtpCodeGenerator() {
        return new FakeOtpCodeGenerator();
    }
}
