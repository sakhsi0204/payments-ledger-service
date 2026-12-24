package com.sakshigautam.ledger.reconciliation;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Shows the last run's result. It is read from the database and not remembered from the run, so a
 * restart can't make a problem look solved, and every server shows the same number.
 */
@Component
class ReconciliationMetrics {

    private final ReconciliationService reconciliation;
    private volatile double mismatches = Double.NaN;   // no run yet

    ReconciliationMetrics(ReconciliationService reconciliation, MeterRegistry metrics) {
        this.reconciliation = reconciliation;
        Gauge.builder("ledger.reconciliation.mismatches", () -> mismatches)
                .description("Mismatches found by the last reconciliation; 0 is healthy").register(metrics);
    }

    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    void refresh() {
        reconciliation.latest().ifPresent(report -> mismatches = report.mismatches());
    }
}
