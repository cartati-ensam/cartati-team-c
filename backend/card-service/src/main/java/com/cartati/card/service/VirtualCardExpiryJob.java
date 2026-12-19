package com.cartati.card.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Automatic expiry of virtual cards (CFL-126): every minute (cartati.card.virtual.expiry-poll-ms), closes the
 * virtual cards whose validity is over.
 *
 * <p>Each card is closed in its OWN transaction ({@link VirtualCardService#expire}, called through the Spring
 * proxy from this other bean), so one failure does not stop the others; it is retried at the next run.
 */
@Component
@ConditionalOnProperty(name = "cartati.card.virtual.expiry-enabled", havingValue = "true", matchIfMissing = true)
public class VirtualCardExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(VirtualCardExpiryJob.class);

    private final VirtualCardService virtualCards;
    private final Clock clock;

    public VirtualCardExpiryJob(VirtualCardService virtualCards, Clock clock) {
        this.virtualCards = virtualCards;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${cartati.card.virtual.expiry-poll-ms}",
            initialDelayString = "${cartati.card.virtual.expiry-poll-ms}")
    public void runNow() {
        run(clock.instant());
    }

    /** Closes every virtual card expired at {@code now}. Returns how many were closed. */
    public int run(Instant now) {
        int closed = 0;
        for (UUID cardId : virtualCards.findExpired(now)) {
            try {
                if (virtualCards.expire(cardId, now)) {
                    closed++;
                }
            } catch (RuntimeException e) {
                log.warn("Expiration de la carte virtuelle id={} reportée ({})", cardId, e.getClass().getSimpleName());
            }
        }
        return closed;
    }
}
