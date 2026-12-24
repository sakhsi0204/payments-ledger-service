package com.sakshigautam.ledger.hold;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.LedgerFixture.Signed;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.security.ClientRole;
import com.sakshigautam.ledger.transfer.TransferService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@IntegrationTest
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HoldIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    HoldService holds;

    @Autowired
    HoldExpiryJob expiryJob;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcTemplate jdbc;

    UUID guest;
    UUID hotel;

    @BeforeEach
    void createAccounts() {
        guest = ledger.accountWith(1_000);
        hotel = ledger.accountWith(0);
    }

    @AfterEach
    void booksStillBalance() {
        ledger.assertInvariantsHold();
    }

    @Test
    void heldMoneyStaysInTheBalanceButCannotBeSpent() {
        MvcTestResult created = post("/holds", hold(700));

        assertThat(created).hasStatus(201);
        Map<String, Object> hold = JsonPath.read(body(created), "$");
        assertThat(hold).containsEntry("status", "ACTIVE").containsEntry("amountPaise", 700)
                .containsEntry("capturedPaise", 0);
        assertThat(Duration.between(Instant.parse((String) hold.get("createdAt")),
                Instant.parse((String) hold.get("expiresAt")))).isEqualTo(Duration.ofDays(7));
        assertThat(ledger.balance(guest)).isEqualTo(1_000);
        assertThat(available()).isEqualTo(300);
        refused(post("/transfers", transfer(301)), 422, "INSUFFICIENT_FUNDS");
        refused(post("/holds", hold(301)), 422, "INSUFFICIENT_FUNDS");
        assertThat(post("/transfers", transfer(300))).hasStatus(201);
    }

    @Test
    void aPartialCapturePaysThatPartAndReleasesTheRest() {
        String id = createHold(700);

        MvcTestResult captured = post("/holds/" + id + "/capture", "{\"amountPaise\": 450}");

        assertThat(captured).hasStatus(200).bodyJson().extractingPath("$.status").isEqualTo("CAPTURED");
        assertThat(captured).bodyJson().extractingPath("$.capturedPaise").isEqualTo(450);
        assertThat(ledger.balance(hotel)).isEqualTo(450);
        assertThat(ledger.balance(guest)).isEqualTo(550);
        assertThat(available()).isEqualTo(550);
    }

    @Test
    void captureWithoutAnAmountTakesTheWholeHold() {
        assertThat(post("/holds/" + createHold(600) + "/capture", null)).hasStatus(200);
        assertThat(post("/holds/" + createHold(400) + "/capture", "{}")).hasStatus(200);
        assertThat(ledger.balance(hotel)).isEqualTo(1_000);
        assertThat(ledger.balance(guest)).isZero();
    }

    @Test
    void captureIsLimitedToTheHold() {
        String id = createHold(700);
        refused(post("/holds/" + id + "/capture", "{\"amountPaise\": 701}"), 400, "VALIDATION_FAILED");
        refused(post("/holds/" + id + "/capture", "{\"amountPaise\": 0}"), 400, "VALIDATION_FAILED");
        assertThat(available()).isEqualTo(300);
    }

    @Test
    void releaseFreesTheMoneyAndEndsTheHold() {
        String id = createHold(700);
        assertThat(post("/holds/" + id + "/release", null)).hasStatus(200)
                .bodyJson().extractingPath("$.status").isEqualTo("RELEASED");
        assertThat(available()).isEqualTo(1_000);
        refused(post("/holds/" + id + "/release", null), 422, "HOLD_NOT_ACTIVE");
        refused(post("/holds/" + id + "/capture", null), 422, "HOLD_NOT_ACTIVE");
    }

    @Test
    void repeatingACaptureWithTheSameKeyPaysOnce() {
        String path = "/holds/" + createHold(700) + "/capture";
        MvcTestResult first = post(ledger.customer, path, "{\"amountPaise\": 200}", "capture-" + path);
        MvcTestResult repeat = post(ledger.customer, path, "{\"amountPaise\": 200}", "capture-" + path);
        assertThat(repeat).hasStatus(200).hasHeader("Idempotent-Replayed", "true");
        assertThat(body(repeat)).isEqualTo(body(first));
        assertThat(ledger.balance(hotel)).isEqualTo(200);
    }

    @Test
    void eachStepSavesItsEvent() {
        String captured = createHold(700);
        post("/holds/" + captured + "/capture", "{\"amountPaise\": 450}");
        String released = createHold(100);
        post("/holds/" + released + "/release", null);

        assertThat(events(captured)).containsExactly("HoldCreated 700", "HoldCaptured 450");
        assertThat(events(released)).containsExactly("HoldCreated 100", "HoldReleased 100");
    }

    @Test
    void theJobReleasesOnlyExpiredHolds() {
        String expired = createHold(700);
        String active = createHold(200);
        jdbc.update("update holds set expires_at = now() - interval '1 second' where id = ?::uuid", expired);
        refused(post("/holds/" + expired + "/capture", null), 422, "HOLD_NOT_ACTIVE");
        accounts.freeze(guest);   // a frozen account must not keep money stuck

        expiryJob.releaseExpired();
        expiryJob.releaseExpired();

        assertThat(status(expired)).isEqualTo("EXPIRED");
        assertThat(status(active)).isEqualTo("ACTIVE");
        assertThat(available()).isEqualTo(800);
        assertThat(events(expired)).containsExactly("HoldCreated 700", "HoldReleased 700");
    }

    @Test
    void frozenAccountsCannotHoldOrCapture() {
        String id = createHold(100);
        accounts.freeze(hotel);
        refused(post("/holds", hold(1)), 422, "ACCOUNT_NOT_ACTIVE");
        refused(post("/holds/" + id + "/capture", null), 422, "ACCOUNT_NOT_ACTIVE");
        assertThat(status(id)).isEqualTo("ACTIVE");
        accounts.unfreeze(hotel);
        accounts.freeze(guest);
        refused(post("/holds/" + id + "/capture", null), 422, "ACCOUNT_NOT_ACTIVE");
        assertThat(post("/holds/" + id + "/release", null)).hasStatus(200);
    }

    @Test
    void onlyTheAccountsOwnerCanUseItsHolds() {
        String id = createHold(100);
        for (Signed stranger : List.of(ledger.newClient(ClientRole.CLIENT), ledger.admin)) {
            refused(post(stranger, "/holds", hold(1), UUID.randomUUID().toString()), 403, "FORBIDDEN");
            for (String action : List.of("capture", "release")) {
                refused(post(stranger, "/holds/" + id + "/" + action, null, UUID.randomUUID().toString()),
                        403, "FORBIDDEN");
            }
        }
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    void refusesInvalidHolds() {
        refused(post("/holds", "{}"), 400, "VALIDATION_FAILED");
        refused(post("/holds", hold(100_000_001)), 400, "VALIDATION_FAILED");
        refused(post("/holds", hold(1).replace(hotel.toString(), guest.toString())), 400, "VALIDATION_FAILED");
        refused(post("/holds", hold(1).replace(hotel.toString(), UUID.randomUUID().toString())), 404, "NOT_FOUND");
        assertThat(available()).isEqualTo(1_000);
    }

    @Test
    void aHoldEndsOnceEvenWhenCapturedAndReleasedTogether() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID id = UUID.fromString(createHold(100));
            List<String> endings = new java.util.concurrent.CopyOnWriteArrayList<>();
            atOnce(12, thread -> {
                try {
                    if (thread % 2 == 0) {
                        ledger.settle(() -> holds.capture(ledger.customer.client(), id, 10L));
                        endings.add("CAPTURED");
                    } else {
                        ledger.settle(() -> holds.release(ledger.customer.client(), id));
                        endings.add("RELEASED");
                    }
                } catch (LedgerException exception) {
                    assertThat(exception.code()).isEqualTo(ErrorCode.HOLD_NOT_ACTIVE);
                }
            });
            assertThat(endings).containsExactly(status(id.toString()));
        }
        assertThat(available()).isEqualTo(ledger.balance(guest));
    }

    @Test
    void holdsAndTransfersTogetherCannotOverspend() throws Exception {
        List<Long> taken = new java.util.concurrent.CopyOnWriteArrayList<>();
        atOnce(40, thread -> {
            try {
                if (thread % 2 == 0) {
                    ledger.settle(() -> holds.create(ledger.customer.client(), guest, hotel, 100, null));
                } else {
                    ledger.settle(() -> transfers.transfer(ledger.customer.client(), guest, hotel, 100, null));
                }
                taken.add(100L);
            } catch (LedgerException exception) {
                assertThat(exception.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
            }
        });
        assertThat(taken).hasSize(10);
        assertThat(available()).isZero();
    }

    private String createHold(long amount) {
        MvcTestResult created = post("/holds", hold(amount));
        assertThat(created).hasStatus(201);
        return JsonPath.read(body(created), "$.holdId");
    }

    private String hold(long amount) {
        return "{\"accountId\": \"%s\", \"destinationAccountId\": \"%s\", \"amountPaise\": %d}"
                .formatted(guest, hotel, amount);
    }

    private String transfer(long amount) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %d}"
                .formatted(guest, hotel, amount);
    }

    private long available() {
        return accounts.get(ledger.customer.client(), guest).availablePaise();
    }

    private String status(String hold) {
        return jdbc.queryForObject("select status from holds where id = ?::uuid", String.class, hold);
    }

    private List<String> events(String hold) {
        return jdbc.queryForList("""
                select event_type || ' ' || (payload ->> 'amountPaise') from outbox_events
                where payload ->> 'holdId' = ? order by id""", String.class, hold);
    }

    private MvcTestResult post(String path, String json) {
        return post(ledger.customer, path, json, UUID.randomUUID().toString());
    }

    private MvcTestResult post(Signed client, String path, String json, String key) {
        var request = mvc.post().uri("/api/v1" + path).header("X-API-Key", client.key())
                .header("Idempotency-Key", key);
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return request.exchange();
    }

    private static void refused(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void atOnce(int threads, IntConsumer action) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> running = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int thread = t;
                running.add(pool.submit(() -> {
                    start.await();
                    action.accept(thread);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : running) {
                future.get();
            }
        }
    }
}
