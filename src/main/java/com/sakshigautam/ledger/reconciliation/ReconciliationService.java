package com.sakshigautam.ledger.reconciliation;

import com.sakshigautam.ledger.reconciliation.ReconciliationReport.Mismatch;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Checks the books against each other and stores a report. It never changes a balance. */
@Service
class ReconciliationService {

    private static final int DETAILS_PER_CHECK = 100;
    private static final long SCHEDULED_RUN_LOCK = 1_402;   // any number, as long as nothing else locks it
    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private record Problem(Mismatch mismatch, long total) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    ReconciliationService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Safe while money is moving, and blocks no transfers: each check is a single query, which sees only
     * finished transfers. REPEATABLE_READ makes all the checks describe the same moment.
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ReconciliationReport run() {
        return checkTheBooks();
    }

    /** For the nightly job. The lock makes sure that only one of several servers does the run. */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public void runUnlessDoneSince(Instant due) {
        boolean mine = jdbc.sql("select pg_try_advisory_xact_lock(?)").param(SCHEDULED_RUN_LOCK)
                .query(Boolean.class).single();
        if (mine && latest().filter(report -> !report.startedAt().isBefore(due)).isEmpty()) {
            checkTheBooks();
        }
    }

    private ReconciliationReport checkTheBooks() {
        Instant startedAt = now();
        long accounts = jdbc.sql("select count(*) from accounts").query(Long.class).single();
        long mismatches = 0;
        List<Mismatch> details = new ArrayList<>();
        for (Check check : Check.values()) {
            List<Problem> problems = violationsOf(check);
            if (!problems.isEmpty()) {
                mismatches += problems.getFirst().total();
                problems.forEach(problem -> details.add(problem.mismatch()));
            }
        }
        Instant finishedAt = now();
        long id = jdbc.sql("""
                insert into reconciliation_runs (started_at, finished_at, accounts_checked, mismatches, details)
                values (?, ?, ?, ?, ?::jsonb) returning id""")
                .params(startedAt.atOffset(ZoneOffset.UTC), finishedAt.atOffset(ZoneOffset.UTC), accounts, mismatches,
                        json.writeValueAsString(details))
                .query(Long.class).single();
        if (mismatches > 0) {
            log.error("Reconciliation run {} found {} mismatches: {}", id, mismatches, details);
        } else {
            log.info("Reconciliation run {}: the books of {} accounts balance", id, accounts);
        }
        return new ReconciliationReport(id, startedAt, finishedAt, accounts, mismatches, details);
    }

    private List<Problem> violationsOf(Check check) {
        return jdbc.sql("select id, problem, count(*) over () as total from (" + check.violations + ") v limit :limit")
                .param("limit", DETAILS_PER_CHECK)
                .query((row, number) -> new Problem(
                        new Mismatch(check, row.getString("id"), row.getString("problem")), row.getLong("total")))
                .list();
    }

    @Transactional(readOnly = true)
    public Optional<ReconciliationReport> latest() {
        return jdbc.sql("select * from reconciliation_runs order by id desc limit 1")
                .query((row, number) -> new ReconciliationReport(row.getLong("id"),
                        row.getObject("started_at", OffsetDateTime.class).toInstant(),
                        row.getObject("finished_at", OffsetDateTime.class).toInstant(),
                        row.getLong("accounts_checked"), row.getLong("mismatches"),
                        List.of(json.readValue(row.getString("details"), Mismatch[].class))))
                .optional();
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);   // PostgreSQL's precision
    }
}
