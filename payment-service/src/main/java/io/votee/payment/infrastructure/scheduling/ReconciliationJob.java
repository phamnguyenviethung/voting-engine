package io.votee.payment.infrastructure.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.votee.payment.application.ReconcileOrdersService;

/** Runs the order reconciliation periodically (votee.payment.reconciliation-enabled). */
@Component
@ConditionalOnProperty(name = "votee.payment.reconciliation-enabled", havingValue = "true", matchIfMissing = true)
class ReconciliationJob {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);
    private final ReconcileOrdersService reconciliation;

    ReconciliationJob(ReconcileOrdersService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${votee.payment.reconciliation-interval:60s}", initialDelayString = "${votee.payment.reconciliation-interval:60s}")
    void run() {
        var report = reconciliation.run();
        if (report.checked() > 0) log.info("reconciled orders: {}", report);
    }
}
