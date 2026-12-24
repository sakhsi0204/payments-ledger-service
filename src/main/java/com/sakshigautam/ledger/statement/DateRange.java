package com.sakshigautam.ledger.statement;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** From the start of one day up to, but not including, the start of another; days are Indian days. */
record DateRange(Instant start, Instant end) {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(9999, 12, 31);

    /** Both days are included; null means no limit on that side. */
    static DateRange of(LocalDate from, LocalDate to) {
        LocalDate first = from == null ? EARLIEST : from;
        LocalDate last = to == null ? LATEST : to;
        if (first.isBefore(EARLIEST) || last.isAfter(LATEST)) {
            throw invalid("Dates must be between " + EARLIEST + " and " + LATEST);
        }
        if (first.isAfter(last)) {
            throw invalid("\"from\" must not be after \"to\"");
        }
        return new DateRange(first.atStartOfDay(INDIA).toInstant(), last.plusDays(1).atStartOfDay(INDIA).toInstant());
    }

    private static LedgerException invalid(String message) {
        return new LedgerException(ErrorCode.VALIDATION_FAILED, message);
    }
}
