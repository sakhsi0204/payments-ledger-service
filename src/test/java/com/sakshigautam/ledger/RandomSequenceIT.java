package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.LedgerModel.Account;
import com.sakshigautam.ledger.common.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Does random things through the API, in an order nobody would think of testing, and after every step
 * compares the ledger with {@link LedgerModel}. A failure shows the steps and the seed; to repeat it, run
 * {@code ./mvnw verify -Dit.test=RandomSequenceIT -Drandom.seed=THE_SEED}. For a longer run, add
 * {@code -Drandom.sequences=5000}.
 */
@IntegrationTest
@Timeout(value = 30, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RandomSequenceIT {

    private static final int SEQUENCES = Integer.getInteger("random.sequences", 500);
    private static final int STEPS = 20;
    private static final int ACCOUNTS = 3;
    private static final int THREADS = 8;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    JdbcTemplate jdbc;

    /** Every outcome seen, such as "transfer INSUFFICIENT_FUNDS". */
    private final Set<String> outcomes = ConcurrentHashMap.newKeySet();

    @Test
    void theLedgerAlwaysAgreesWithTheModel() throws Exception {
        long seed = Long.getLong("random.seed", System.nanoTime());
        System.out.println("RandomSequenceIT seed: " + seed);

        // The sequences share only External funding, so running some at once doesn't change their outcome.
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < SEQUENCES; i++) {
                int number = i;
                running.add(pool.submit(() -> new Sequence(new Random(seed + number)).run(
                        "seed " + seed + ", sequence " + number)));
            }
            try {
                for (Future<?> sequence : running) {
                    sequence.get();
                }
            } catch (Exception failure) {
                pool.shutdownNow();
                throw failure;
            }
        }
        ledger.assertInvariantsHold();

        // Proves that the random choices reach every action, and every reason to refuse it.
        assertThat(outcomes).contains(
                "deposit OK", "deposit ACCOUNT_NOT_ACTIVE",
                "transfer OK", "transfer ACCOUNT_NOT_ACTIVE", "transfer INSUFFICIENT_FUNDS", "transfer VALIDATION_FAILED",
                "reverse OK", "reverse ACCOUNT_NOT_ACTIVE", "reverse INSUFFICIENT_FUNDS", "reverse ALREADY_REVERSED",
                "hold OK", "hold ACCOUNT_NOT_ACTIVE", "hold INSUFFICIENT_FUNDS", "hold VALIDATION_FAILED",
                "capture OK", "capture ACCOUNT_NOT_ACTIVE", "capture HOLD_NOT_ACTIVE", "capture VALIDATION_FAILED",
                "release OK", "release HOLD_NOT_ACTIVE",
                "freeze OK", "freeze ACCOUNT_NOT_ACTIVE", "unfreeze OK", "unfreeze ACCOUNT_NOT_ACTIVE",
                "close OK", "close BALANCE_NOT_ZERO");
    }

    /** One run on its own accounts. Everything is chosen by number, so a seed always gives the same steps. */
    private class Sequence {

        private final Random random;
        private final LedgerModel model = new LedgerModel();
        private final List<UUID> accounts = new ArrayList<>();
        private final List<String> transfers = new ArrayList<>();
        private final List<String> holds = new ArrayList<>();
        private final List<String> steps = new ArrayList<>();

        Sequence(Random random) {
            this.random = random;
        }

        void run(String name) {
            try {
                for (int i = 0; i < ACCOUNTS; i++) {
                    accounts.add(ledger.accountWith(0));
                    model.accounts.add(new Account());
                }
                deposit(0, 1_000);
                for (int i = 0; i < STEPS; i++) {
                    step();
                    compareAccounts();
                }
                compareEntries();
            } catch (AssertionError | RuntimeException failure) {
                throw new AssertionError(name + ", steps:\n" + String.join("\n", steps), failure);
            }
        }

        private void step() {
            int account = random.nextInt(ACCOUNTS);
            int other = random.nextInt(ACCOUNTS);
            long amount = 1 + random.nextInt(600);
            int choice = random.nextInt(100);
            if (choice < 10) {
                deposit(account, amount);
            } else if (choice < 35) {
                transfer(account, other, amount);
            } else if (choice < 50) {
                hold(account, other, amount);
            } else if (choice < 62 && !holds.isEmpty()) {
                int hold = random.nextInt(holds.size());
                send("capture", "/holds/" + holds.get(hold) + "/capture", "{\"amountPaise\": %d}".formatted(amount),
                        model.capture(hold, amount), 200);
            } else if (choice < 70 && !holds.isEmpty()) {
                int hold = random.nextInt(holds.size());
                send("release", "/holds/" + holds.get(hold) + "/release", null, model.release(hold), 200);
            } else if (choice < 82 && !transfers.isEmpty()) {
                int transfer = random.nextInt(transfers.size());
                send("reverse", "/transfers/" + transfers.get(transfer) + "/reverse", null, model.reverse(transfer), 201);
            } else if (choice < 86) {
                send("freeze", "/accounts/" + accounts.get(account) + "/freeze", null, model.setFrozen(account, true), 200);
            } else if (choice < 95) {
                send("unfreeze", "/accounts/" + accounts.get(account) + "/unfreeze", null,
                        model.setFrozen(account, false), 200);
            } else {
                send("close", "/accounts/" + accounts.get(account) + "/close", null, model.close(account), 200);
            }
        }

        private void deposit(int to, long amount) {
            send("deposit", "/deposits", "{\"accountId\": \"%s\", \"amountPaise\": %d}".formatted(accounts.get(to), amount),
                    model.deposit(to, amount), 201);
        }

        private void transfer(int from, int to, long amount) {
            Map<String, Object> answer = send("transfer", "/transfers",
                    "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %d}"
                            .formatted(accounts.get(from), accounts.get(to), amount),
                    model.transfer(from, to, amount), 201);
            if (answer.containsKey("transferId")) {
                transfers.add((String) answer.get("transferId"));
            }
            assertThat(transfers).hasSize(model.transferCount());
        }

        private void hold(int from, int to, long amount) {
            Map<String, Object> answer = send("hold", "/holds",
                    "{\"accountId\": \"%s\", \"destinationAccountId\": \"%s\", \"amountPaise\": %d}"
                            .formatted(accounts.get(from), accounts.get(to), amount),
                    model.hold(from, to, amount), 201);
            if (answer.containsKey("holdId")) {
                holds.add((String) answer.get("holdId"));
            }
            assertThat(holds).hasSize(model.holdCount());
        }

        /** Sends a request, checks the answer against the model's, and sometimes sends it twice. */
        private Map<String, Object> send(String action, String path, String json, Set<ErrorCode> refusals, int success) {
            String key = UUID.randomUUID().toString();
            steps.add(action + " " + path + " " + json + " -> expected " + (refusals.isEmpty() ? "OK" : refusals));
            MvcTestResult result = post(path, json, key);
            Map<String, Object> answer = JsonPath.read(body(result), "$");
            if (refusals.isEmpty()) {
                assertThat(result).hasStatus(success);
                outcomes.add(action + " OK");
            } else {
                ErrorCode code = ErrorCode.valueOf(String.valueOf(answer.get("code")));
                assertThat(code).isIn(refusals);
                assertThat(result).hasStatus(code.status());
                outcomes.add(action + " " + code);
            }
            if (!path.startsWith("/accounts") && random.nextInt(5) == 0) {
                steps.add("  the same request again");
                assertThat(body(post(path, json, key))).isEqualTo(body(result));
            }
            return answer;
        }

        /** Like a real client, sends the request again after CONCURRENT_UPDATE. */
        private MvcTestResult post(String path, String json, String key) {
            while (true) {
                var request = mvc.post().uri("/api/v1" + path).header("X-API-Key", ledger.keyFor(path))
                        .header("Idempotency-Key", key);
                if (json != null) {
                    request.contentType(MediaType.APPLICATION_JSON).content(json);
                }
                MvcTestResult result = request.exchange();
                if (!body(result).contains(ErrorCode.CONCURRENT_UPDATE.name())) {
                    return result;
                }
            }
        }

        private void compareAccounts() {
            for (int i = 0; i < ACCOUNTS; i++) {
                Account expected = model.accounts.get(i);
                assertThat(jdbc.queryForObject("select status || ' ' || balance_paise || ' ' || held_paise "
                        + "from accounts where id = ?", String.class, accounts.get(i))).as("account " + i)
                        .isEqualTo(expected.status + " " + expected.balance + " " + expected.held);
            }
        }

        private void compareEntries() {
            for (int i = 0; i < ACCOUNTS; i++) {
                assertThat(jdbc.queryForList("select amount_paise from entries where account_id = ? order by id",
                        Long.class, accounts.get(i))).as("entries of account " + i)
                        .isEqualTo(model.accounts.get(i).entries);
            }
        }
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }
}
