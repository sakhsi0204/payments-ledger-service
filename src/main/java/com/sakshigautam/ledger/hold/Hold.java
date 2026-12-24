package com.sakshigautam.ledger.hold;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** Money reserved for a payment. It ends exactly once: captured, released or expired. */
@Entity
@Table(name = "holds")
class Hold {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private UUID accountId;
    private UUID destinationAccountId;
    private long amountPaise;
    private long capturedPaise;

    @Enumerated(EnumType.STRING)
    private HoldStatus status;

    private Instant expiresAt;
    private Instant createdAt;

    protected Hold() {
    }

    Hold(UUID accountId, UUID destinationAccountId, long amountPaise, Instant now, Duration lifetime) {
        this.accountId = accountId;
        this.destinationAccountId = destinationAccountId;
        this.amountPaise = amountPaise;
        this.status = HoldStatus.ACTIVE;
        this.createdAt = now;
        this.expiresAt = now.plus(lifetime);
    }

    /** Past its expiry time a hold can't be captured, even if the expiry job hasn't reached it yet. */
    void capture(long paise, Instant now) {
        requireActive();
        if (isDue(now)) {
            throw new LedgerException(ErrorCode.HOLD_NOT_ACTIVE, "Hold " + id + " has expired");
        }
        if (paise <= 0 || paise > amountPaise) {
            throw new LedgerException(ErrorCode.VALIDATION_FAILED,
                    "The capture must be between 1 and " + amountPaise + " paise, the amount of the hold");
        }
        status = HoldStatus.CAPTURED;
        capturedPaise = paise;
    }

    void release() {
        requireActive();
        status = HoldStatus.RELEASED;
    }

    void expire() {
        requireActive();
        status = HoldStatus.EXPIRED;
    }

    boolean isActive() {
        return status == HoldStatus.ACTIVE;
    }

    boolean isDue(Instant now) {
        return !now.isBefore(expiresAt);
    }

    private void requireActive() {
        if (!isActive()) {
            throw new LedgerException(ErrorCode.HOLD_NOT_ACTIVE,
                    "Hold " + id + " is already " + status.name().toLowerCase());
        }
    }

    UUID getId() {
        return id;
    }

    UUID getAccountId() {
        return accountId;
    }

    UUID getDestinationAccountId() {
        return destinationAccountId;
    }

    long getAmountPaise() {
        return amountPaise;
    }

    long getCapturedPaise() {
        return capturedPaise;
    }

    HoldStatus getStatus() {
        return status;
    }

    Instant getExpiresAt() {
        return expiresAt;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
