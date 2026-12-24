package com.sakshigautam.ledger.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReconciliationJobTest {

    /** 02:00 in India is 20:30 UTC on the day before. */
    @ParameterizedTest
    @CsvSource({
        "2027-01-20T20:29:59Z, 2027-01-19T20:30:00Z",
        "2027-01-20T20:30:00Z, 2027-01-20T20:30:00Z",
        "2027-01-21T12:00:00Z, 2027-01-20T20:30:00Z",
        "2026-12-31T20:00:00Z, 2026-12-30T20:30:00Z"
    })
    void findsTheLastTwoOClockInIndia(Instant now, Instant due) {
        assertThat(ReconciliationJob.lastDue(now)).isEqualTo(due);
    }
}
