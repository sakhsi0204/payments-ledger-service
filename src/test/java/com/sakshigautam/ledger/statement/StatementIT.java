package com.sakshigautam.ledger.statement;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.security.ClientRole;
import com.sakshigautam.ledger.statement.StatementService.Line;
import com.sakshigautam.ledger.statement.StatementService.Page;
import com.sakshigautam.ledger.transfer.TransferService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@IntegrationTest
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StatementIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    StatementService statements;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcTemplate jdbc;

    UUID account;
    UUID other;

    @BeforeEach
    void createAccounts() {
        account = ledger.accountWith(1_000);
        other = ledger.accountWith(1_000);
    }

    @AfterEach
    void booksStillBalance() {
        ledger.assertInvariantsHold();
    }

    @Test
    void showsEachEntryWithTheBalanceAfterIt() {
        send(account, other, 300, "rent");
        send(other, account, 50, null);

        MvcTestResult result = get(account, "");

        assertThat(result).hasStatus(200);
        assertThat(JsonPath.<List<Object>>read(body(result), "$.entries[*].type"))
                .containsExactly("TRANSFER", "TRANSFER", "DEPOSIT");
        assertThat(JsonPath.<List<Object>>read(body(result), "$.entries[*].amountPaise")).containsExactly(50, -300, 1_000);
        assertThat(JsonPath.<List<Object>>read(body(result), "$.entries[*].balanceAfterPaise"))
                .containsExactly(750, 700, 1_000);
        assertThat(JsonPath.<List<Object>>read(body(result), "$.entries[*].reference"))
                .containsExactly(null, "rent", null);
        assertThat(JsonPath.<Object>read(body(result), "$.nextCursor")).isNull();
    }

    @Test
    void anUnusedAccountHasAnEmptyStatement() {
        assertThat(get(ledger.accountWith(0), "")).hasStatus(200).bodyJson()
                .isStrictlyEqualTo("{\"entries\": [], \"nextCursor\": null}");
    }

    @Test
    void pagesJoinUpExactly() {
        for (int i = 1; i <= 9; i++) {
            send(account, other, i, null);
        }
        List<Line> everything = page(null, 100).entries();
        assertThat(everything).hasSize(10);

        // 10 entries: pages that divide them evenly, unevenly, one by one, and all at once.
        for (int limit : new int[] {1, 3, 5, 10, 11}) {
            assertThat(allPages(limit)).as("pages of " + limit).isEqualTo(everything);
        }
        assertThat(page(null, 10).nextCursor()).isNull();
        assertThat(page(null, 9).nextCursor()).isNotNull();
    }

    @Test
    void newEntriesDoNotDisturbSomeoneReadingPages() throws Exception {
        for (int i = 0; i < 30; i++) {
            send(account, other, 1, null);
        }
        transfers.deposit(account, 100_000_000, null);   // enough to keep the writers going
        AtomicBoolean reading = new AtomicBoolean(true);
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            List<Future<?>> writers = new ArrayList<>();
            for (int w = 0; w < 3; w++) {
                boolean out = w % 2 == 0;
                writers.add(pool.submit(() -> {
                    while (reading.get()) {
                        ledger.settle(() -> transfers.transfer(ledger.customer.client(),
                                out ? account : other, out ? other : account, 1, null));
                    }
                }));
            }
            try {
                for (int round = 0; round < 10; round++) {
                    List<Line> read = allPages(4);
                    List<Long> expected = jdbc.queryForList(
                            "select id from entries where account_id = ? and id <= ? order by id desc", Long.class,
                            account, read.getFirst().entryId());
                    assertThat(read).extracting(Line::entryId).isEqualTo(expected);
                    for (int i = 0; i < read.size() - 1; i++) {
                        assertThat(read.get(i).balanceAfterPaise() - read.get(i).amountPaise())
                                .isEqualTo(read.get(i + 1).balanceAfterPaise());
                    }
                }
            } finally {
                reading.set(false);
            }
            for (Future<?> writer : writers) {
                writer.get();
            }
        }
    }

    @Test
    void filtersByIndianDaysAndKeepsTheRealBalance() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        send(account, other, 300, null);
        assertThat(entryCount(get(account, "?from=" + today + "&to=" + today))).isEqualTo(2);
        assertThat(entryCount(get(account, "?from=" + today.plusDays(1)))).isZero();
        assertThat(entryCount(get(account, "?to=" + today.minusDays(1)))).isZero();

        MvcTestResult secondPage = get(account, "?from=" + today + "&limit=1&cursor="
                + JsonPath.read(body(get(account, "?from=" + today + "&limit=1")), "$.nextCursor"));
        assertThat(secondPage).bodyJson().extractingPath("$.entries[0].balanceAfterPaise").isEqualTo(1_000);
    }

    @Test
    void onlyTheOwnerAndAdminsCanReadIt() {
        assertThat(mvc.get().uri("/api/v1/accounts/" + account + "/statement")
                .header("X-API-Key", ledger.admin.key())).hasStatus(200);
        assertThat(mvc.get().uri("/api/v1/accounts/" + account + "/statement")
                .header("X-API-Key", ledger.newClient(ClientRole.CLIENT).key())).hasStatus(403);
    }

    @ParameterizedTest
    @CsvSource({
        "limit=0, limit", "limit=101, limit", "limit=many, limit", "cursor=-1, cursor", "cursor=abc, cursor",
        "from=31-01-2027, from", "to=2027-02-30, to"
    })
    void refusesInvalidParametersByName(String query, String parameter) {
        MvcTestResult result = get(account, "?" + query);
        assertThat(result).hasStatus(400).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo(parameter);
    }

    @Test
    void refusesReversedDates() {
        assertThat(get(account, "?from=2027-02-01&to=2027-01-01")).hasStatus(400)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
    }

    private List<Line> allPages(int limit) {
        List<Line> lines = new ArrayList<>();
        Long cursor = null;
        do {
            Page page = page(cursor, limit);
            lines.addAll(page.entries());
            cursor = page.nextCursor();
        } while (cursor != null);
        return lines;
    }

    private Page page(Long cursor, int limit) {
        return statements.read(ledger.customer.client(), account, cursor, limit, DateRange.of(null, null));
    }

    private void send(UUID from, UUID to, long amount, String reference) {
        transfers.transfer(ledger.customer.client(), from, to, amount, reference);
    }

    private MvcTestResult get(UUID id, String query) {
        return mvc.get().uri("/api/v1/accounts/" + id + "/statement" + query)
                .header("X-API-Key", ledger.customer.key()).exchange();
    }

    private static int entryCount(MvcTestResult result) {
        assertThat(result).hasStatus(200);
        return JsonPath.<List<Object>>read(body(result), "$.entries").size();
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
