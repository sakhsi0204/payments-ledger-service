package com.sakshigautam.ledger.notification;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.sakshigautam.ledger.outbox.EventType;
import java.util.List;
import java.util.UUID;

/** The parts of an event that notifications need. Other fields are ignored, so events can gain new ones. */
@JsonIgnoreProperties(ignoreUnknown = true)
record IncomingEvent(long eventId, EventType type, List<UUID> accountIds, long amountPaise) {

    IncomingEvent {
        if (type == null || accountIds == null || accountIds.size() != 2) {
            throw new IllegalArgumentException("An event needs a type and two accounts");
        }
    }
}
