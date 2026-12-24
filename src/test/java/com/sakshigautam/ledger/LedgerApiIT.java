package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.security.CurrentClient;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The API from request to database. Signs in directly, because API keys arrive in build step 5. */
@IntegrationTest
class LedgerApiIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Test
    void moneyMovesFromDepositToTransfer() {
        String from = created(post("/accounts", "{\"name\": \"Rent\"}"), "$.accountId");
        String to = created(post("/accounts", "{\"name\": \"Landlord\"}"), "$.accountId");
        created(post("/deposits", "{\"accountId\": \"%s\", \"amountPaise\": 200000}".formatted(from)), "$.depositId");

        MvcTestResult transfer = post("/transfers", transferBody(from, to, "150000"));

        String id = created(transfer, "$.transferId");
        assertThat(transfer).bodyJson().extractingPath("$.status").isEqualTo("POSTED");
        assertThat(transfer).bodyJson().extractingPath("$.entries[0].amountPaise").isEqualTo(-150000);
        assertThat(transfer).bodyJson().extractingPath("$.entries[1].amountPaise").isEqualTo(150000);
        assertThat(get("/transfers/" + id)).hasStatus(200).bodyJson().isStrictlyEqualTo(body(transfer));
        assertThat(get("/accounts/" + from)).hasStatus(200).bodyJson()
                .extractingPath("$.balancePaise").isEqualTo(50000);
    }

    @Test
    void refusalsCarryAStableCode() {
        UUID account = ledger.accountWith(100);
        UUID other = ledger.accountWith(0);

        refused(post("/transfers", transferBody(account, other, "101")), 422, "INSUFFICIENT_FUNDS");
        refused(post("/transfers", transferBody(account, account, "1")), 400, "VALIDATION_FAILED");
        refused(post("/accounts/" + account + "/close", ""), 409, "BALANCE_NOT_ZERO");
        refused(get("/accounts/" + UUID.randomUUID()), 404, "NOT_FOUND");
        assertThat(post("/accounts/" + other + "/freeze", "")).hasStatus(200);
        refused(post("/transfers", transferBody(account, other, "1")), 422, "ACCOUNT_NOT_ACTIVE");
        assertThat(post("/accounts/" + other + "/unfreeze", "")).hasStatus(200);
        assertThat(post("/transfers", transferBody(account, other, "1"))).hasStatus(201);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.5", "\"abc\"", "null", "99999999999999999999"})
    void amountsMustBeWholePaise(String amount) {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);
        assertThat(post("/transfers", transferBody(from, to, amount))).hasStatus(400);
        assertThat(ledger.balance(from)).isEqualTo(1_000);
    }

    @Test
    void theApiIsClosedWithoutCredentials() {
        assertThat(mvc.get().uri("/api/v1/accounts/" + UUID.randomUUID())).hasStatus(401);
        assertThat(mvc.post().uri("/api/v1/deposits")).hasStatus(401);
    }

    private MvcTestResult post(String path, String json) {
        return mvc.post().uri("/api/v1" + path).with(authentication(signedIn()))
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult get(String path) {
        return mvc.get().uri("/api/v1" + path).with(authentication(signedIn())).exchange();
    }

    private TestingAuthenticationToken signedIn() {
        return new TestingAuthenticationToken(new CurrentClient(ledger.client()), null, List.of());
    }

    private static String transferBody(Object from, Object to, String amount) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %s}".formatted(from, to, amount);
    }

    private static String created(MvcTestResult result, String idPath) {
        assertThat(result).hasStatus(201);
        return JsonPath.read(body(result), idPath);
    }

    private static void refused(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
