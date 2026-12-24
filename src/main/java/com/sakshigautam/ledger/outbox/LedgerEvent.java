package com.sakshigautam.ledger.outbox;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What an event tells consumers. The publisher adds the event ID, which is the outbox row's ID. */
public record LedgerEvent(int schemaVersion, EventType type, UUID transactionId, List<UUID> accountIds,
        long amountPaise, Instant occurredAt) {

    public LedgerEvent(EventType type, UUID transactionId, List<UUID> accountIds, long amountPaise,
            Instant occurredAt) {
        this(1, type, transactionId, accountIds, amountPaise, occurredAt);
    }
}
