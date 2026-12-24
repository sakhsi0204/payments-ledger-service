package com.sakshigautam.ledger.reconciliation;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * The result of one run.
 *
 * @param mismatches how many problems there are; 0 means the books balance
 * @param details    the first problems of each check
 */
record ReconciliationReport(long runId, Instant startedAt, Instant finishedAt, long accountsChecked, long mismatches,
        List<Mismatch> details) {

    /** @param id the account or transaction at fault; missing when the problem is in the books as a whole */
    @Schema(name = "Mismatch")
    record Mismatch(Check check, @JsonInclude(JsonInclude.Include.NON_NULL) String id, String problem) {
    }
}
