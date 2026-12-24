package com.sakshigautam.ledger.outbox;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Saves events next to the money movement, so neither can exist without the other. */
@Component
public class Outbox {

    private final OutboxEventRepository events;
    private final JsonMapper json;

    Outbox(OutboxEventRepository events, JsonMapper json) {
        this.events = events;
        this.json = json;
    }

    /** MANDATORY: refuses to run outside the transaction that moves the money. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(LedgerEvent event, UUID key) {
        events.save(new OutboxEvent(event, key, json.writeValueAsString(event)));
    }
}
