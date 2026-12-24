package com.sakshigautam.ledger.posting;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A money movement as it was written to the ledger. */
public record PostedTransaction(UUID id, Instant createdAt, List<Line> lines) {

    public record Line(UUID accountId, long amountPaise) {
    }

    /** The amount that moved: the sum of the money-in lines. */
    public long amountPaise() {
        return lines.stream().mapToLong(Line::amountPaise).filter(amount -> amount > 0).sum();
    }
}
