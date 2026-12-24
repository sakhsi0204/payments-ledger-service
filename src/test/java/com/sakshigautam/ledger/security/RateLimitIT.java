package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.LedgerFixture.Signed;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.transfer.TransferService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** With a limit of 3 a new request is possible every 20 seconds, much longer than a test takes. */
@IntegrationTest
class RateLimitIT {

    private static final int LIMIT = 3;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcTemplate jdbc;

    Signed client;
    UUID account;

    @BeforeEach
    void createLimitedClient() {
        client = ledger.newClient(ClientRole.CLIENT);
        limit(client, LIMIT);
        account = accounts.create(client.client(), "Limited").getId();
        transfers.deposit(account, 1_000, null);
    }

    @Test
    void overTheLimitTheAnswerIs429WithRetryAfter() {
        for (int i = 0; i < LIMIT; i++) {
            assertThat(get(client)).hasStatus(200);
        }

        MvcTestResult refused = get(client);

        assertThat(refused).hasStatus(429).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.code").isEqualTo("RATE_LIMITED");
        assertThat(Integer.parseInt(refused.getResponse().getHeader("Retry-After"))).isBetween(1, 20);
    }

    @Test
    void otherClientsAndPublicPagesAreNotAffected() {
        for (int i = 0; i <= LIMIT; i++) {
            get(client);
        }
        assertThat(get(client)).hasStatus(429);
        assertThat(get(ledger.admin)).hasStatus(200);
        assertThat(mvc.get().uri("/actuator/health")).hasStatus(200);
    }

    @Test
    void adminsHaveALimitToo() {
        Signed admin = ledger.newClient(ClientRole.ADMIN);
        limit(admin, 1);
        assertThat(get(admin)).hasStatus(200);
        assertThat(get(admin)).hasStatus(429);
    }

    @Test
    void aLimitedTransferMovesNothingAndItsKeyStaysUsable() {
        UUID receiver = ledger.accountWith(0);
        for (int i = 0; i < LIMIT; i++) {
            get(client);
        }
        String key = UUID.randomUUID().toString();
        assertThat(transfer(receiver, key)).hasStatus(429);
        assertThat(ledger.balance(receiver)).isZero();

        limit(client, 100);
        assertThat(transfer(receiver, key)).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(ledger.balance(receiver)).isEqualTo(10);
    }

    @Test
    void requestsAtTheSameMomentCannotSlipPast() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            List<Future<Integer>> running = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                running.add(pool.submit(() -> get(client).getResponse().getStatus()));
            }
            for (Future<Integer> request : running) {
                statuses.add(request.get());
            }
        }
        assertThat(statuses).containsOnly(200, 429);
        assertThat(statuses.stream().filter(status -> status == 200)).hasSize(LIMIT);
    }

    private void limit(Signed signed, int requestsPerMinute) {
        jdbc.update("update api_clients set rate_limit = ? where id = ?", requestsPerMinute, signed.client().id());
    }

    private MvcTestResult get(Signed signed) {
        return mvc.get().uri("/api/v1/accounts/" + account).header("X-API-Key", signed.key()).exchange();
    }

    private MvcTestResult transfer(UUID receiver, String key) {
        return mvc.post().uri("/api/v1/transfers").header("X-API-Key", client.key()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": 10}".formatted(account, receiver))
                .exchange();
    }
}
