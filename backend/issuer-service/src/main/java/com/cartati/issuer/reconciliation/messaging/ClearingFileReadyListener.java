package com.cartati.issuer.reconciliation.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import com.cartati.issuer.reconciliation.service.ReconciliationService;

/**
 * Starts the reconciliation when switch-service announces the clearing file (CFL-116).
 * The message is acknowledged once the batch is committed. After 3 failed attempts (application.yml) it goes
 * to the dead-letter queue: put it back in the queue to run the day again, nothing is stored twice.
 * Off when cartati.consumers.enabled=false (most tests have no RabbitMQ).
 */
@Component
public class ClearingFileReadyListener {

    private static final Logger log = LoggerFactory.getLogger(ClearingFileReadyListener.class);

    private final ReconciliationService reconciliation;

    public ClearingFileReadyListener(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @RabbitListener(queues = ClearingFileReadyEvent.QUEUE, autoStartup = "${cartati.consumers.enabled:true}")
    public void onClearingFileReady(ClearingFileReadyEvent event) {
        ReconciliationService.Outcome outcome = reconciliation.reconcile(event);
        log.info("clearing.file.ready eventId={} fileId={} : {}", event.eventId(), event.fileId(), outcome);
    }
}
