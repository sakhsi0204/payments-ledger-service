package com.sakshigautam.ledger.notification;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Turns each event into one notification, however many times the event arrives. */
@Service
class NotificationService {

    private static final String CONSUMER = "notifications";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    NotificationService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Marks the event as handled and saves the notification in one transaction, so after a crash
     * either both exist or neither does. If two copies arrive at once, the second waits here for the
     * first, and is then skipped.
     */
    @Transactional
    public void handle(String eventJson) {
        IncomingEvent event = json.readValue(eventJson, IncomingEvent.class);
        int isNew = jdbc.sql("insert into processed_events (consumer, event_id) values (?, ?) on conflict do nothing")
                .params(CONSUMER, event.eventId()).update();
        if (isNew == 0) {
            return;
        }
        Notification notification = Notification.about(event);
        jdbc.sql("insert into notifications (event_id, account_id, message) values (?, ?, ?)")
                .params(event.eventId(), notification.accountId(), notification.message()).update();
    }
}
