package com.sakshigautam.ledger.outbox;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** An event waiting to be published, or already published. */
@Entity
@Table(name = "outbox_events")
class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private UUID transactionId;

    @Enumerated(EnumType.STRING)
    private EventType eventType;

    private UUID aggregateId;

    @JdbcTypeCode(SqlTypes.JSON)
    private String payload;

    private Instant createdAt;
    private Instant publishedAt;
    private int attempts;

    protected OutboxEvent() {
    }

    OutboxEvent(LedgerEvent event, UUID aggregateId, String payload) {
        this.transactionId = event.transactionId();
        this.eventType = event.type();
        this.aggregateId = aggregateId;
        this.payload = payload;
        this.createdAt = event.occurredAt();
    }
}
