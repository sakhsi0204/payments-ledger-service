package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
class ReversalIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcTemplate jdbc;

    UUID sender;
    UUID receiver;
    UUID transfer;

    @BeforeEach
    void sendMoney() {
        sender = ledger.accountWith(1_000);
        receiver = ledger.accountWith(0);
        transfer = send(sender, receiver, 300);
    }

    @AfterEach
    void booksStillBalance() {
        ledger.assertInvariantsHold();
    }

    @Test
    void aReversalSendsTheMoneyBackAndKeepsTheOriginal() {
        List<Map<String, Object>> original = entriesOf(transfer);

        MvcTestResult reversed = reverse(transfer);

        assertThat(reversed).hasStatus(201);
        Map<String, Object> response = JsonPath.read(body(reversed), "$");
        assertThat(response).containsEntry("transferId", transfer.toString()).containsEntry("amountPaise", 300);
        assertThat(ledger.balance(sender)).isEqualTo(1_000);
        assertThat(ledger.balance(receiver)).isZero();
        assertThat(entriesOf(transfer)).hasSize(2).isEqualTo(original);
        assertThat(entriesOf(UUID.fromString((String) response.get("reversalId"))))
                .extracting(entry -> entry.get("account_id"), entry -> entry.get("amount_paise"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple(receiver, -300L),
                        org.assertj.core.groups.Tuple.tuple(sender, 300L));
    }

    @Test
    void aReversedTransferSaysSo() {
        assertThat(get(transfer)).bodyJson().extractingPath("$.status").isEqualTo("POSTED");
        reverse(transfer);
        assertThat(get(transfer)).bodyJson().extractingPath("$.status").isEqualTo("REVERSED");
    }

    @Test
    void aReversalSavesItsReasonAndItsEvent() {
        assertThat(post("/transfers/" + transfer + "/reverse", "{\"reference\": \"sent by mistake\"}")).hasStatus(201);

        assertThat(jdbc.queryForMap("""
                select t.type, t.reference, o.event_type, o.aggregate_id,
                       o.payload ->> 'reversesTransactionId' as reverses
                from transactions t join outbox_events o on o.transaction_id = t.id where t.reverses_id = ?""", transfer))
                .containsEntry("type", "REVERSAL").containsEntry("reference", "sent by mistake")
                .containsEntry("event_type", "TransferReversed").containsEntry("aggregate_id", receiver)
                .containsEntry("reverses", transfer.toString());
    }

    @Test
    void aTransferCanBeReversedOnlyOnce() {
        send(sender, receiver, 500);   // so the receiver could afford a second reversal
        assertThat(reverse(transfer)).hasStatus(201);
        refused(reverse(transfer), 409, "ALREADY_REVERSED");
        assertThat(ledger.balance(receiver)).isEqualTo(500);
    }

    @Test
    void refusedWhenTheReceiverHasSpentTheMoney() {
        send(receiver, ledger.accountWith(0), 1);
        refused(reverse(transfer), 422, "INSUFFICIENT_FUNDS");
        assertThat(ledger.balance(sender)).isEqualTo(700);
        send(sender, receiver, 1);
        assertThat(reverse(transfer)).hasStatus(201);
    }

    @Test
    void refusedWhileEitherAccountIsFrozen() {
        for (UUID account : List.of(sender, receiver)) {
            accounts.freeze(account);
            refused(reverse(transfer), 422, "ACCOUNT_NOT_ACTIVE");
            accounts.unfreeze(account);
        }
        assertThat(reverse(transfer)).hasStatus(201);
    }

    @Test
    void onlyTransfersCanBeReversed() {
        String reversal = JsonPath.read(body(reverse(transfer)), "$.reversalId");
        refused(reverse(UUID.fromString(reversal)), 404, "NOT_FOUND");
        refused(reverse(transfers.deposit(sender, 5, null).id()), 404, "NOT_FOUND");
    }

    @Test
    void onlyAdminsCanReverse() {
        refused(mvc.post().uri("/api/v1/transfers/" + transfer + "/reverse")
                .header("X-API-Key", ledger.customer.key()).header("Idempotency-Key", UUID.randomUUID()).exchange(),
                403, "FORBIDDEN");
        assertThat(ledger.balance(receiver)).isEqualTo(300);
    }

    @Test
    void manyReversalsAtOnceMoveTheMoneyBackOnce() throws Exception {
        send(sender, receiver, 700);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                running.add(pool.submit(() -> {
                    start.await();
                    try {
                        ledger.settle(() -> transfers.reverse(transfer, null));
                        succeeded.incrementAndGet();
                    } catch (LedgerException exception) {
                        assertThat(exception.code()).isEqualTo(ErrorCode.ALREADY_REVERSED);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : running) {
                future.get();
            }
        }
        assertThat(succeeded).hasValue(1);
        assertThat(ledger.balance(sender)).isEqualTo(300);
        assertThat(ledger.balance(receiver)).isEqualTo(700);
    }

    private UUID send(UUID from, UUID to, long amount) {
        return transfers.transfer(ledger.customer.client(), from, to, amount, null).id();
    }

    private List<Map<String, Object>> entriesOf(UUID transaction) {
        return jdbc.queryForList("select * from entries where transaction_id = ? order by id", transaction);
    }

    private MvcTestResult reverse(UUID id) {
        return post("/transfers/" + id + "/reverse", null);
    }

    private MvcTestResult post(String path, String json) {
        var request = mvc.post().uri("/api/v1" + path).header("X-API-Key", ledger.admin.key())
                .header("Idempotency-Key", UUID.randomUUID());
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return request.exchange();
    }

    private MvcTestResult get(UUID id) {
        return mvc.get().uri("/api/v1/transfers/" + id).header("X-API-Key", ledger.customer.key()).exchange();
    }

    private static void refused(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
