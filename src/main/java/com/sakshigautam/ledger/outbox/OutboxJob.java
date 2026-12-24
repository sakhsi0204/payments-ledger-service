package com.sakshigautam.ledger.outbox;

import java.time.Duration;
import java.time.Instant;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Looks for unsent events several times a second, and keeps going while it finds some. */
@Component
class OutboxJob {

    private static final Duration PAUSE_WHEN_NOT_READY = Duration.ofSeconds(10);

    private final OutboxPublisher publisher;
    private final EventSender sender;
    private Instant pausedUntil = Instant.MIN;
    private volatile boolean stopping;

    OutboxJob(OutboxPublisher publisher, EventSender sender) {
        this.publisher = publisher;
        this.sender = sender;
    }

    @Scheduled(fixedDelayString = "${ledger.outbox-poll}")
    void publish() {
        if (stopping || Instant.now().isBefore(pausedUntil)) {
            return;
        }
        if (!sender.isReady()) {
            pausedUntil = Instant.now().plus(PAUSE_WHEN_NOT_READY);
            return;
        }
        while (!stopping && publisher.publishBatch() > 0) {
            // The next batch follows at once.
        }
    }

    /** At shutdown the current batch is finished, so its events aren't sent again at the next start. */
    @EventListener(ContextClosedEvent.class)
    void stop() {
        stopping = true;
    }
}
