package com.sakshigautam.ledger.posting;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/** One money movement. Never changed once written; its lines are the {@link Entry} rows. */
@Entity
@Immutable
@Table(name = "transactions")
class LedgerTransaction {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Enumerated(EnumType.STRING)
    private TransactionType type;

    private String reference;
    private UUID reversesId;
    private UUID holdId;
    private Instant createdAt;

    protected LedgerTransaction() {
    }

    /** @param holdId set only for hold transactions; {@code reversesId} only for reversals */
    LedgerTransaction(TransactionType type, String reference, UUID holdId, UUID reversesId, Instant createdAt) {
        this.type = type;
        this.reference = reference;
        this.holdId = holdId;
        this.reversesId = reversesId;
        this.createdAt = createdAt;
    }

    UUID getId() {
        return id;
    }

    TransactionType getType() {
        return type;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
