package com.sakshigautam.ledger.outbox;

/** The Kafka topics. */
public final class EventTopics {

    public static final String EVENTS = "ledger.events";
    /** Events that could not be sent or handled, for a person to look at. */
    public static final String DEAD_LETTERS = "ledger.events.dlt";

    private EventTopics() {
    }
}
