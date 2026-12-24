package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.LedgerFixture.Signed;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.transfer.TransferService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Real keys against the real database: who can see and use what. */
@IntegrationTest
class ApiAccessIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    ApiKeys keys;

    @Autowired
    JdbcTemplate jdbc;

    Signed owner;
    Signed other;
    UUID ownersAccount;
    UUID othersAccount;

    @BeforeEach
    void createTwoClients() {
        owner = ledger.newClient(ClientRole.CLIENT);
        other = ledger.newClient(ClientRole.CLIENT);
        ownersAccount = accounts.create(owner.client(), "Owner's").getId();
        othersAccount = accounts.create(other.client(), "Other's").getId();
        transfers.deposit(ownersAccount, 1_000, null);
    }

    @Test
    void onlyTheOwnerAndAdminsSeeAnAccount() {
        assertThat(get(owner.key(), "/accounts/" + ownersAccount)).hasStatus(200);
        assertThat(get(ledger.admin.key(), "/accounts/" + ownersAccount)).hasStatus(200);
        forbidden(get(other.key(), "/accounts/" + ownersAccount));
    }

    @Test
    void newAccountsBelongToTheClientThatCreatedThem() {
        String response = body(post(other.key(), "/accounts", "{\"name\": \"Mine\"}"));
        String id = com.jayway.jsonpath.JsonPath.read(response, "$.accountId");
        assertThat(get(other.key(), "/accounts/" + id)).hasStatus(200);
        forbidden(get(owner.key(), "/accounts/" + id));
    }

    @Test
    void nobodyCanSpendFromSomeoneElsesAccount() {
        forbidden(post(other.key(), "/transfers", transfer(ownersAccount, othersAccount)));
        forbidden(post(ledger.admin.key(), "/transfers", transfer(ownersAccount, othersAccount)));
        assertThat(ledger.balance(ownersAccount)).isEqualTo(1_000);
        assertThat(ledger.balance(othersAccount)).isZero();
    }

    @Test
    void bothSidesAndAdminsSeeATransferButNobodyElse() {
        MvcTestResult sent = post(owner.key(), "/transfers", transfer(ownersAccount, othersAccount));
        assertThat(sent).hasStatus(201);
        String path = "/transfers/" + com.jayway.jsonpath.JsonPath.read(body(sent), "$.transferId");

        assertThat(get(owner.key(), path)).hasStatus(200);
        assertThat(get(other.key(), path)).hasStatus(200);
        assertThat(get(ledger.admin.key(), path)).hasStatus(200);
        forbidden(get(ledger.newClient(ClientRole.CLIENT).key(), path));
    }

    @Test
    void ordinaryClientsCannotUseAdminEndpoints() {
        forbidden(post(owner.key(), "/deposits",
                "{\"accountId\": \"%s\", \"amountPaise\": 1}".formatted(ownersAccount)));
        for (String action : new String[] {"freeze", "unfreeze", "close"}) {
            forbidden(post(owner.key(), "/accounts/" + ownersAccount + "/" + action, ""));
        }
        assertThat(ledger.balance(ownersAccount)).isEqualTo(1_000);
    }

    @Test
    void aStolenHashIsNotAKey() {
        String hash = jdbc.queryForObject("select key_hash from api_clients where id = ?", String.class,
                owner.client().id());
        assertThat(hash).isEqualTo(ApiKeys.hash(owner.key())).doesNotContain(owner.key());
        assertThat(get(hash, "/accounts/" + ownersAccount)).hasStatus(401);
    }

    @Test
    void replacingAKeyStopsTheOldOneAndKeepsTheAccounts() {
        String newKey = UUID.randomUUID() + "-replaced";
        keys.save(owner.client(), "Owner", newKey);
        assertThat(get(owner.key(), "/accounts/" + ownersAccount)).hasStatus(401);
        assertThat(get(newKey, "/accounts/" + ownersAccount)).hasStatus(200);
    }

    private MvcTestResult get(String key, String path) {
        return mvc.get().uri("/api/v1" + path).header("X-API-Key", key).exchange();
    }

    private MvcTestResult post(String key, String path, String json) {
        return mvc.post().uri("/api/v1" + path).header("X-API-Key", key).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String transfer(UUID from, UUID to) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": 100}".formatted(from, to);
    }

    private static void forbidden(MvcTestResult result) {
        assertThat(result).hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
