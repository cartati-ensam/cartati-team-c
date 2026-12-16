package com.cartati.issuer.authorization.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A clock the tests control: fixed at START, and moved forward on purpose
 * ("6 minutes later") to test the expiry of a one-time code without waiting.
 * Call reset() before each test so that the tests don't see each other's time.
 */
public class TestClock extends Clock {

    private final Instant start;
    private volatile Instant now;

    public TestClock(Instant start) {
        this.start = start;
        this.now = start;
    }

    public void advance(Duration duration) {
        now = now.plus(duration);
    }

    public void reset() {
        now = start;
    }

    @Override
    public Instant instant() {
        return now;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;   // always UTC, like the service
    }
}
