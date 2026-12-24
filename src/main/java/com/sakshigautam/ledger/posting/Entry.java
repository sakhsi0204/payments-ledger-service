package com.sakshigautam.ledger.posting;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** One line of a transaction: money into (positive) or out of (negative) one account. Never changed. */
@Entity
@Immutable
@Table(name = "entries")
class Entry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private UUID transactionId;
    private UUID accountId;
    private long amountPaise;
    private Instant createdAt;

    protected Entry() {
    }

    Entry(UUID transactionId, UUID accountId, long amountPaise, Instant createdAt) {
        this.transactionId = transactionId;
        this.accountId = accountId;
        this.amountPaise = amountPaise;
        this.createdAt = createdAt;
    }

    UUID getAccountId() {
        return accountId;
    }

    long getAmountPaise() {
        return amountPaise;
    }
}
