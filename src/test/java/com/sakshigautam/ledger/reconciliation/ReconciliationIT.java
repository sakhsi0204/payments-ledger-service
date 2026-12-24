package com.sakshigautam.ledger.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.reconciliation.ReconciliationReport.Mismatch;
import com.sakshigautam.ledger.transfer.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@IntegrationTest
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class ReconciliationIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    TransferService transfers;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    ReconciliationJob job;

    @Autowired
    ReconciliationMetrics metrics;

    @Autowired
    MeterRegistry registry;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManager entityManager;

    UUID account;
    UUID other;

    @BeforeEach
    void createAccounts() {
        account = ledger.accountWith(1_000);
        other = ledger.accountWith(0);
        transfers.transfer(ledger.customer.client(), account, other, 300, null);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            entityManager.flush();   // in a test that is rolled back nothing commits, so write it now
        }
    }

    @Test
    void goodBooksHaveNoMismatches() {
        MvcTestResult result = call(HttpMethod.POST, "", ledger.admin.key());

        assertThat(result).hasStatus(201);
        assertThat(JsonPath.<Integer>read(body(result), "$.mismatches")).isZero();
        assertThat(JsonPath.<List<?>>read(body(result), "$.details")).isEmpty();
        assertThat(JsonPath.<Integer>read(body(result), "$.accountsChecked").longValue()).isEqualTo(ledger.count("accounts"));
        assertThat(body(call(HttpMethod.GET, "/latest", ledger.admin.key()))).isEqualTo(body(result));
    }

    @Test
    void aCorruptedBalanceIsReportedAndLeftAsItIs() {
        jdbc.update("update accounts set balance_paise = balance_paise + 5 where id = ?", account);
        try {
            MvcTestResult result = call(HttpMethod.POST, "", ledger.admin.key());

            assertThat(JsonPath.<Integer>read(body(result), "$.mismatches")).isEqualTo(1);
            assertThat(JsonPath.<String>read(body(result), "$.details[0].check")).isEqualTo("ACCOUNT_BALANCE");
            assertThat(JsonPath.<String>read(body(result), "$.details[0].id")).isEqualTo(account.toString());
            assertThat(JsonPath.<String>read(body(result), "$.details[0].problem"))
                    .isEqualTo("balance is 705 paise, but its entries sum to 700");
            assertThat(body(call(HttpMethod.GET, "/latest", ledger.admin.key()))).isEqualTo(body(result));
            assertThat(ledger.balance(account)).isEqualTo(705);
            metrics.refresh();
            assertThat(mismatchesShown()).isEqualTo(1);
        } finally {
            jdbc.update("update accounts set balance_paise = balance_paise - 5 where id = ?", account);
        }
        assertThat(reconciliation.run().mismatches()).isZero();
        metrics.refresh();
        assertThat(mismatchesShown()).isZero();
    }

    private double mismatchesShown() {
        return registry.get("ledger.reconciliation.mismatches").gauge().value();
    }

    // Each of these breaks the books inside a transaction that is rolled back at the end.

    @Test
    @Transactional
    void findsATransactionThatDoesNotSumToZero() {
        UUID transaction = transaction("TRANSFER", null);
        event(transaction);
        jdbc.update("""
                insert into entries (transaction_id, account_id, amount_paise, balance_after_paise)
                values (?, ?, 100, 800)""", transaction, account);
        jdbc.update("update accounts set balance_paise = balance_paise + 100 where id = ?", account);

        assertThat(reconciliation.run().details()).containsExactly(
                new Mismatch(Check.TRANSACTION_ENTRIES, transaction.toString(),
                        "has 1 entries that sum to 100 paise instead of 0"),
                new Mismatch(Check.ALL_ENTRIES, null, "all entries together sum to 100 paise instead of 0"));
    }

    @Test
    @Transactional
    void findsAWrongHeldAmount() {
        jdbc.update("update accounts set held_paise = 50 where id = ?", account);
        assertThat(reconciliation.run().details()).containsExactly(new Mismatch(Check.HELD_AMOUNT, account.toString(),
                "50 paise are held, but its active holds sum to 0"));
    }

    @Test
    @Transactional
    void findsANegativeAvailableBalance() {
        jdbc.execute("alter table accounts drop constraint accounts_available_not_negative");
        jdbc.update("update accounts set balance_paise = -1 where id = ?", account);
        assertThat(reconciliation.run().details()).extracting(Mismatch::check)
                .containsExactly(Check.ACCOUNT_BALANCE, Check.AVAILABLE_BALANCE);
    }

    @Test
    @Transactional
    void findsATransactionWithoutAnEvent() {
        UUID hold = UUID.randomUUID();
        jdbc.update("""
                insert into holds (id, account_id, destination_account_id, amount_paise, captured_paise, status,
                    expires_at, created_at) values (?, ?, ?, 5, 0, 'RELEASED', now(), now())""", hold, account, other);
        UUID transaction = transaction("RELEASE", hold);
        assertThat(reconciliation.run().details()).containsExactly(
                new Mismatch(Check.MISSING_EVENT, transaction.toString(), "has no outbox event"));
    }

    @Test
    @Transactional
    void countsEveryMismatchButListsAHundredPerCheck() {
        for (int i = 0; i < 130; i++) {
            transaction("TRANSFER", null);
        }
        ReconciliationReport report = reconciliation.run();
        assertThat(report.mismatches()).isEqualTo(260);   // no entries and no event, 130 times each
        assertThat(report.details()).hasSize(200);
    }

    @Test
    void transfersInProgressAreNotMistakenForMismatches() throws Exception {
        AtomicBoolean checking = new AtomicBoolean(true);
        UUID rich = ledger.accountWith(10_000_000);
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> writers = new ArrayList<>();
            for (int w = 0; w < 4; w++) {
                writers.add(pool.submit(() -> {
                    while (checking.get()) {
                        ledger.settle(() -> transfers.transfer(ledger.customer.client(), rich, other, 1, null));
                    }
                }));
            }
            try {
                for (int i = 0; i < 20; i++) {
                    assertThat(reconciliation.run().details()).isEmpty();
                    makeRunDue();
                    job.runIfDue();
                    assertThat(reconciliation.latest().orElseThrow().details()).isEmpty();
                }
            } finally {
                checking.set(false);
            }
            for (Future<?> writer : writers) {
                writer.get();
            }
        }
    }

    @Test
    void theAppRunsItAtStartup() {
        // The database was empty when the app started, so a run was due.
        await().atMost(Duration.ofSeconds(30)).until(() -> ledger.count("reconciliation_runs") > 0);
    }

    @Test
    void aMissedRunIsMadeUpForOnce() {
        makeRunDue();
        long before = ledger.count("reconciliation_runs");

        job.runIfDue();
        assertThat(ledger.count("reconciliation_runs")).isEqualTo(before + 1);

        job.runIfDue();
        assertThat(ledger.count("reconciliation_runs")).isEqualTo(before + 1);
    }

    @Test
    void onlyAdminsCanUseIt() {
        assertThat(call(HttpMethod.POST, "", ledger.customer.key())).hasStatus(403);
        assertThat(call(HttpMethod.GET, "/latest", ledger.customer.key())).hasStatus(403);
    }

    @Test
    @Transactional
    void withoutAnyRunThereIsNoLatest() {
        jdbc.update("delete from reconciliation_runs");
        assertThat(call(HttpMethod.GET, "/latest", ledger.admin.key())).hasStatus(404)
                .bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
    }

    private void makeRunDue() {
        jdbc.update("update reconciliation_runs set started_at = started_at - interval '2 days'");
    }

    private UUID transaction(String type, UUID hold) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into transactions (id, type, hold_id) values (?, ?, ?)", id, type, hold);
        return id;
    }

    private void event(UUID transaction) {
        jdbc.update("""
                insert into outbox_events (transaction_id, event_type, aggregate_id, payload)
                values (?, 'TransferPosted', ?, '{}')""", transaction, account);
    }

    private MvcTestResult call(HttpMethod method, String path, String key) {
        return mvc.method(method).uri("/api/v1/admin/reconciliation" + path).header("X-API-Key", key).exchange();
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }
}
