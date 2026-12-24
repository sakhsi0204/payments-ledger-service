package com.sakshigautam.ledger.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Hands events to listeners inside this app, for the live demo, which has no Kafka. A listener that
 * throws makes the event count as not sent, so it is tried again.
 */
class InProcessEventSender implements EventSender {

    private static final Logger log = LoggerFactory.getLogger(InProcessEventSender.class);

    private final ApplicationEventPublisher listeners;

    InProcessEventSender(ApplicationEventPublisher listeners) {
        this.listeners = listeners;
    }

    @Override
    public boolean isReady() {
        return true;
    }

    @Override
    public void send(EventMessage event) {
        listeners.publishEvent(event);
    }

    /** There is no dead-letter topic here; the event stays in the outbox, marked, and in the log. */
    @Override
    public void sendToDeadLetters(EventMessage event, Exception reason) {
        log.error("Event {} is given up on: {}", event.id(), event.json(), reason);
    }
}
