package com.sakshigautam.ledger.posting;

import com.sakshigautam.ledger.account.Account;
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
    private long balanceAfterPaise;
    private Instant createdAt;

    protected Entry() {
    }

    /** Create it right after applying the amount, so it records the resulting balance. */
    Entry(UUID transactionId, Account account, long amountPaise, Instant createdAt) {
        this.transactionId = transactionId;
        this.accountId = account.getId();
        this.amountPaise = amountPaise;
        this.balanceAfterPaise = account.getBalancePaise();
        this.createdAt = createdAt;
    }

    UUID getAccountId() {
        return accountId;
    }

    long getAmountPaise() {
        return amountPaise;
    }
}
