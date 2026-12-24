package com.sakshigautam.ledger.outbox;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What an event tells consumers. The publisher adds the event ID, which is the outbox row's ID. The hold ID is there only for holds. */
public record LedgerEvent(int schemaVersion, EventType type, UUID transactionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) UUID holdId, List<UUID> accountIds, long amountPaise,
        Instant occurredAt) {

    public LedgerEvent(EventType type, UUID transactionId, UUID holdId, List<UUID> accountIds,
            long amountPaise, Instant occurredAt) {
        this(1, type, transactionId, holdId, accountIds, amountPaise, occurredAt);
    }
}
