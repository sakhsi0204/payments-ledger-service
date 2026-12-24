package com.sakshigautam.ledger.outbox;

/** Where the outbox delivers its events. */
interface EventSender {

    /** False if nothing can be sent now, such as while Kafka is down. The events then simply wait. */
    boolean isReady();

    /** Returns once the event has safely arrived, and throws if it hasn't. */
    void send(EventMessage event) throws Exception;

    /** Puts aside an event that keeps failing, for a person to look at. Throws if that fails too. */
    void sendToDeadLetters(EventMessage event, Exception reason) throws Exception;
}
