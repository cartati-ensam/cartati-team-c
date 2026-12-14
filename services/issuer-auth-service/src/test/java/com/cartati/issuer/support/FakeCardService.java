package com.cartati.issuer.support;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.cartati.issuer.client.CardServiceClient;
import com.cartati.issuer.dto.CardVerificationRequest;
import com.cartati.issuer.dto.CardVerificationResponse;

/**
 * Replaces the real card-service HTTP client in tests: answers what the test chose, and counts the calls.
 * Hand-written on purpose: Mockito does not run on the Java 25 installed on some machines.
 */
public class FakeCardService extends CardServiceClient {

    public volatile Function<CardVerificationRequest, CardVerificationResponse> behaviour;
    public final AtomicInteger calls = new AtomicInteger();

    public FakeCardService() {
        super(null);
    }

    @Override
    public CardVerificationResponse verify(CardVerificationRequest request) {
        calls.incrementAndGet();
        return behaviour.apply(request);
    }
}
