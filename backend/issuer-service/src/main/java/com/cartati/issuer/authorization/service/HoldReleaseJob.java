package com.cartati.issuer.authorization.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every minute, gives back the reservations that were never captured (CFL-159): {@link HoldService}. */
@Component
@ConditionalOnProperty(name = "cartati.issuer.hold-release.enabled", havingValue = "true", matchIfMissing = true)
public class HoldReleaseJob {

    private final HoldService holds;

    public HoldReleaseJob(HoldService holds) {
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${cartati.issuer.hold-release.every:PT60S}")
    public void releaseExpiredHolds() {
        holds.releaseExpired();
    }
}
