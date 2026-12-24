package com.sakshigautam.ledger.account;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.security.CurrentClient;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** An account and the rules about what may happen to it. */
@Entity
@Table(name = "accounts")
public class Account {

    /** Where all money enters the ledger; the only account allowed to go negative. */
    public static final UUID EXTERNAL_FUNDING = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private UUID ownerClientId;
    private String name;

    @Enumerated(EnumType.STRING)
    private AccountKind kind;

    @Enumerated(EnumType.STRING)
    private AccountStatus status;

    private long balancePaise;
    private long heldPaise;

    @Version
    private long version;

    private Instant createdAt;

    protected Account() {
    }

    private Account(AccountKind kind, UUID ownerClientId, String name) {
        this.kind = kind;
        this.ownerClientId = ownerClientId;
        this.name = name;
        this.status = AccountStatus.ACTIVE;
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public static Account customer(UUID ownerClientId, String name) {
        return new Account(AccountKind.CUSTOMER, ownerClientId, name);
    }

    static Account system(String name) {
        return new Account(AccountKind.SYSTEM, null, name);
    }

    /**
     * Applies one ledger entry to the cached balance: positive is money in, negative is money out.
     * Call it only through PostingService, which also writes the entry.
     */
    public void apply(long amountPaise) {
        requireActive();
        if (amountPaise < 0 && isCustomer()) {
            requireAvailable(-amountPaise);
        }
        balancePaise = Math.addExact(balancePaise, amountPaise);
    }

    /** Sets money aside for a hold. It stays in the balance but can't be spent. */
    public void reserve(long amountPaise) {
        requireActive();
        requireAvailable(amountPaise);
        heldPaise += amountPaise;
    }

    /** Frees money set aside by a hold. Allowed on a frozen account, because no money leaves it. */
    public void unreserve(long amountPaise) {
        if (amountPaise > heldPaise) {
            throw new IllegalStateException("Account " + id + " has less than " + amountPaise + " paise on hold");
        }
        heldPaise -= amountPaise;
    }

    public void requireActive() {
        if (status != AccountStatus.ACTIVE) {
            throw new LedgerException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                    "Account " + id + " is " + status.name().toLowerCase());
        }
    }

    private void requireAvailable(long amountPaise) {
        if (amountPaise > availablePaise()) {
            throw new LedgerException(ErrorCode.INSUFFICIENT_FUNDS,
                    "Account " + id + " doesn't have enough available money");
        }
    }

    public void freeze() {
        requireNotClosed();
        status = AccountStatus.FROZEN;
    }

    public void unfreeze() {
        requireNotClosed();
        status = AccountStatus.ACTIVE;
    }

    public void close() {
        if (balancePaise != 0) {
            throw new LedgerException(ErrorCode.BALANCE_NOT_ZERO, "Account " + id + " still has money in it");
        }
        status = AccountStatus.CLOSED;
    }

    private void requireNotClosed() {
        if (status == AccountStatus.CLOSED) {
            throw new LedgerException(ErrorCode.ACCOUNT_NOT_ACTIVE, "Account " + id + " is closed");
        }
    }

    public boolean isOwnedBy(CurrentClient client) {
        return client.id().equals(ownerClientId);
    }

    public boolean isCustomer() {
        return kind == AccountKind.CUSTOMER;
    }

    /** What can be spent now: the balance minus money reserved by holds. */
    public long availablePaise() {
        return balancePaise - heldPaise;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public long getBalancePaise() {
        return balancePaise;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
