package com.sakshigautam.ledger.reconciliation;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reconciles every night at 02:00 Indian time. It asks every minute, starting when the app starts,
 * whether there has been a run since the last 02:00. That way a run that was missed because the app was
 * down or the computer asleep, or that failed, is made up for within a minute.
 */
@Component
class ReconciliationJob {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final LocalTime TIME = LocalTime.of(2, 0);

    private final ReconciliationService reconciliation;

    ReconciliationJob(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    void runIfDue() {
        reconciliation.runUnlessDoneSince(lastDue(Instant.now()));
    }

    /** The most recent 02:00 in India, today's or yesterday's. */
    static Instant lastDue(Instant now) {
        ZonedDateTime today = now.atZone(INDIA).with(TIME);
        return (today.toInstant().isAfter(now) ? today.minusDays(1) : today).toInstant();
    }
}
