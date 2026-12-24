package com.sakshigautam.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.LedgerFixture.Signed;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.security.ClientRole;
import com.sakshigautam.ledger.transfer.TransferService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Invariant 6: a key moves money at most once and always gets the same response. */
@IntegrationTest
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class IdempotencyIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    Idempotency idempotency;

    @Autowired
    IdempotencyKeys keys;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcTemplate jdbc;

    UUID from;
    UUID to;
    String key;

    @BeforeEach
    void setUp() {
        from = ledger.accountWith(1_000);
        to = ledger.accountWith(0);
        key = UUID.randomUUID().toString();
    }

    @AfterEach
    void booksStillBalance() {
        ledger.assertInvariantsHold();
    }

    @Test
    void aRepeatGetsTheSameResponseAndMovesNoMoney() {
        MvcTestResult first = transfer(key, 100);
        MvcTestResult repeat = transfer(key, 100);

        assertThat(first).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(repeat).hasStatus(201).hasHeader("Idempotent-Replayed", "true")
                .hasContentType(MediaType.APPLICATION_JSON);
        assertThat(body(repeat)).isEqualTo(body(first));
        assertThat(ledger.balance(to)).isEqualTo(100);
    }

    @Test
    void tenCopiesAtOnceMoveMoneyOnce() throws Exception {
        List<MvcTestResult> results = tenAtOnce(() -> transfer(key, 100));

        assertThat(results).allSatisfy(result -> assertThat(result).hasStatus(201));
        assertThat(results.stream().map(IdempotencyIT::body).distinct()).hasSize(1);
        assertThat(results.stream().filter(IdempotencyIT::replayed)).hasSize(9);
        assertThat(ledger.balance(to)).isEqualTo(100);
    }

    @Test
    void tenRefusedCopiesAtOnceAllGetTheSameRefusal() throws Exception {
        List<MvcTestResult> results = tenAtOnce(() -> transfer(key, 5_000));

        assertThat(results).allSatisfy(result -> assertThat(result).hasStatus(422)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON));
        assertThat(results.stream().map(IdempotencyIT::body).distinct()).hasSize(1);
        assertThat(ledger.balance(from)).isEqualTo(1_000);
    }

    @Test
    void aRefusalIsRememberedToo() {
        MvcTestResult refused = transfer(key, 1_500);
        assertThat(refused).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");

        transfers.deposit(from, 1_000, null);

        assertThat(body(transfer(key, 1_500))).isEqualTo(body(refused));
        assertThat(ledger.balance(to)).isZero();
        assertThat(transfer(UUID.randomUUID().toString(), 1_500)).hasStatus(201);
    }

    @Test
    void theSameKeyWithADifferentBodyIsRefused() {
        assertThat(transfer(key, 100)).hasStatus(201);

        MvcTestResult changed = transfer(key, 101);

        assertThat(changed).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(ledger.balance(to)).isEqualTo(100);
        assertThat(transfer(key, 100)).hasStatus(201);   // the original still replays
    }

    @Test
    void formattingDoesNotMakeItADifferentRequest() {
        assertThat(transfer(key, 100)).hasStatus(201);
        String reordered = "{ \"amountPaise\":100,\n \"toAccountId\":\"%s\", \"fromAccountId\":\"%s\" }"
                .formatted(to, from);
        assertThat(post(ledger.customer, "/transfers", key, reordered)).hasStatus(201);
        assertThat(ledger.balance(to)).isEqualTo(100);
    }

    @Test
    void depositsAreProtectedToo() {
        String json = "{\"accountId\": \"%s\", \"amountPaise\": 70}".formatted(to);
        MvcTestResult first = post(ledger.admin, "/deposits", key, json);
        assertThat(first).hasStatus(201);
        assertThat(body(post(ledger.admin, "/deposits", key, json))).isEqualTo(body(first));
        assertThat(ledger.balance(to)).isEqualTo(70);
    }

    @Test
    void twoClientsCanUseTheSameKey() {
        Signed other = ledger.newClient(ClientRole.CLIENT);
        UUID othersAccount = accounts.create(other.client(), "Other's").getId();
        transfers.deposit(othersAccount, 500, null);

        assertThat(transfer(key, 100)).hasStatus(201);
        assertThat(post(other, "/transfers", key, json(othersAccount, to, 30))).hasStatus(201);
        assertThat(ledger.balance(to)).isEqualTo(130);
    }

    @Test
    void anExpiredKeyCountsAsNew() {
        transfer(key, 100);
        jdbc.update("update idempotency_keys set expires_at = now() where key = ?", key);

        assertThat(replayed(transfer(key, 200))).isFalse();
        assertThat(ledger.balance(to)).isEqualTo(300);
        assertThat(replayed(transfer(key, 200))).isTrue();
    }

    @Test
    void cleanupDeletesOnlyExpiredKeys() {
        String fresh = UUID.randomUUID().toString();
        transfer(key, 1);
        transfer(fresh, 1);
        jdbc.update("update idempotency_keys set expires_at = now() where key = ?", key);

        keys.deleteExpired();

        assertThat(jdbc.queryForList("select key from idempotency_keys where key in (?, ?)", String.class, key, fresh))
                .containsExactly(fresh);
    }

    @Test
    void aCrashFreesTheKeyAndUndoesTheMoney() {
        UUID client = ledger.customer.client().id();
        assertThatThrownBy(() -> idempotency.run(client, key, "test", "body", () -> {
            transfers.transfer(ledger.customer.client(), from, to, 100, null);
            throw new IllegalStateException("crash");
        })).hasMessage("crash");
        assertThat(ledger.balance(to)).isZero();

        ResponseEntity<String> retry = idempotency.run(client, key, "test", "body", () -> "done");
        assertThat(retry.getBody()).isEqualTo("\"done\"");
        assertThat(retry.getHeaders().containsHeader("Idempotent-Replayed")).isFalse();
    }

    @Test
    void afterAConflictTheSameKeyCanBeSentAgain() {
        UUID client = ledger.customer.client().id();
        assertThatThrownBy(() -> idempotency.run(client, key, "test", "body", () -> {
            transfers.transfer(ledger.customer.client(), from, to, 100, null);
            throw new LedgerException(ErrorCode.CONCURRENT_UPDATE, "busy");
        })).hasMessage("busy");
        assertThat(ledger.balance(to)).isZero();

        assertThat(idempotency.run(client, key, "test", "body", () -> "done").getBody()).isEqualTo("\"done\"");
    }

    @Test
    void theKeyIsRequired() {
        for (String path : List.of("/transfers", "/deposits")) {
            String json = path.equals("/transfers") ? json(from, to, 1)
                    : "{\"accountId\": \"%s\", \"amountPaise\": 1}".formatted(to);
            assertThat(mvc.post().uri("/api/v1" + path).header("X-API-Key", ledger.keyFor(path))
                    .contentType(MediaType.APPLICATION_JSON).content(json)).hasStatus(400)
                    .bodyJson().extractingPath("$.errors[0].field").isEqualTo("Idempotency-Key");
        }
        assertThat(transfer(" ", 1)).hasStatus(400);
        assertThat(ledger.balance(to)).isZero();
    }

    private MvcTestResult transfer(String key, long amount) {
        return post(ledger.customer, "/transfers", key, json(from, to, amount));
    }

    private MvcTestResult post(Signed client, String path, String key, String json) {
        return mvc.post().uri("/api/v1" + path).header("X-API-Key", client.key()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String json(UUID from, UUID to, long amount) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %d}".formatted(from, to, amount);
    }

    private static List<MvcTestResult> tenAtOnce(Callable<MvcTestResult> request) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<Future<MvcTestResult>> running = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.await();
                return request.call();
            })).toList();
            start.countDown();
            List<MvcTestResult> results = new java.util.ArrayList<>();
            for (Future<MvcTestResult> future : running) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static boolean replayed(MvcTestResult result) {
        return result.getResponse().containsHeader("Idempotent-Replayed");
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
