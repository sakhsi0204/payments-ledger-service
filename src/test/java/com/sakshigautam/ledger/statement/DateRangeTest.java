package com.sakshigautam.ledger.statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class DateRangeTest {

    private static final LocalDate JAN_31 = LocalDate.of(2027, 1, 31);

    @Test
    void oneDayIsMidnightToMidnightInIndia() {
        assertThat(DateRange.of(JAN_31, JAN_31)).isEqualTo(new DateRange(
                Instant.parse("2027-01-30T18:30:00Z"), Instant.parse("2027-01-31T18:30:00Z")));
    }

    @Test
    void eitherSideCanBeOpen() {
        Instant now = Instant.parse("2027-01-31T12:00:00Z");
        assertThat(DateRange.of(null, null).start()).isBefore(now);
        assertThat(DateRange.of(null, null).end()).isAfter(now);
        assertThat(DateRange.of(JAN_31, null).end()).isAfter(now);
        assertThat(DateRange.of(null, JAN_31).start()).isBefore(now);
    }

    @Test
    void refusesReversedAndAbsurdDates() {
        refused(JAN_31, JAN_31.minusDays(1));
        refused(LocalDate.MIN, null);
        refused(null, LocalDate.MAX);
        refused(LocalDate.MAX, null);
    }

    private static void refused(LocalDate from, LocalDate to) {
        assertThatExceptionOfType(LedgerException.class).isThrownBy(() -> DateRange.of(from, to))
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }
}
