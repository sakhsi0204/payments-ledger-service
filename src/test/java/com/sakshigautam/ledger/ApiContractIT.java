package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.common.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** What clients can rely on: status codes, error codes, the error format and the API docs. */
@IntegrationTest
class ApiContractIT {

    private static final String ANY_ID = "01a2a762-a1d5-7985-b17c-c256a6fceaca";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    UUID from;
    UUID to;

    @BeforeEach
    void createAccounts() {
        from = ledger.accountWith(1_000);
        to = ledger.accountWith(0);
    }

    // Every endpoint, by the status it gives when all is well and when it isn't

    @Test
    void everyEndpointSucceedsWithItsDocumentedStatus() {
        assertThat(send("POST", "/accounts", "{\"name\": \"Savings\"}")).hasStatus(201);
        assertThat(send("GET", "/accounts/" + from, null)).hasStatus(200);
        assertThat(send("POST", "/deposits", deposit(from, 5))).hasStatus(201);
        MvcTestResult transfer = send("POST", "/transfers", transfer(from, to, 5));
        assertThat(transfer).hasStatus(201);
        assertThat(send("GET", "/transfers/" + JsonPath.read(body(transfer), "$.transferId"), null)).hasStatus(200);
        assertThat(send("POST", "/accounts/" + from + "/freeze", null)).hasStatus(200);
        assertThat(send("POST", "/accounts/" + from + "/unfreeze", null)).hasStatus(200);
        assertThat(send("POST", "/accounts/" + ledger.accountWith(0) + "/close", null)).hasStatus(200);
    }

    @ParameterizedTest
    @CsvSource({
        "GET,  /accounts/{id}", "GET, /accounts/{id}/statement", "POST, /accounts/{id}/freeze", "POST, /accounts/{id}/unfreeze",
        "POST, /accounts/{id}/close", "GET, /transfers/{id}", "POST, /transfers/{id}/reverse",
        "POST, /holds/{id}/capture", "POST, /holds/{id}/release"
    })
    void unknownAndMalformedIds(String method, String path) {
        refused(send(method, path.replace("{id}", ANY_ID), null), 404, "NOT_FOUND");
        MvcTestResult malformed = send(method, path.replace("{id}", "not-an-id"), null);
        refused(malformed, 400, "VALIDATION_FAILED");
        assertThat(fieldsAtFault(malformed)).containsExactly("id");
    }

    @Test
    void unknownAccountsInABody() {
        refused(send("POST", "/transfers", transfer(from, ANY_ID, 1)), 404, "NOT_FOUND");
        refused(send("POST", "/deposits", deposit(ANY_ID, 1)), 404, "NOT_FOUND");
    }

    @Test
    void frozenAndClosedAccounts() {
        UUID closed = ledger.accountWith(0);
        send("POST", "/accounts/" + closed + "/close", null);
        refused(send("POST", "/accounts/" + closed + "/freeze", null), 422, "ACCOUNT_NOT_ACTIVE");
        refused(send("POST", "/accounts/" + closed + "/unfreeze", null), 422, "ACCOUNT_NOT_ACTIVE");
        refused(send("POST", "/deposits", deposit(closed, 1)), 422, "ACCOUNT_NOT_ACTIVE");
        refused(send("POST", "/transfers", transfer(from, closed, 1)), 422, "ACCOUNT_NOT_ACTIVE");
    }

    @Test
    void aTransferCannotExceedTheLimitOfTenLakhRupees() {
        refused(send("POST", "/transfers", transfer(from, to, 100_000_001)), 400, "VALIDATION_FAILED");
        refused(send("POST", "/transfers", transfer(from, to, 100_000_000)), 422, "INSUFFICIENT_FUNDS");
    }

    @Test
    void aDepositHasTheSameLimit() {
        refused(send("POST", "/deposits", deposit(to, 100_000_001)), 400, "VALIDATION_FAILED");
        refused(send("POST", "/deposits", deposit(to, Long.MAX_VALUE)), 400, "VALIDATION_FAILED");
        assertThat(ledger.balance(to)).isZero();
        assertThat(send("POST", "/deposits", deposit(to, 100_000_000))).hasStatus(201);
    }

    // Validation

    @Test
    void reportsEveryInvalidFieldAtOnce() {
        MvcTestResult result = send("POST", "/transfers", "{\"amountPaise\": 0}");
        refused(result, 400, "VALIDATION_FAILED");
        assertThat(fieldsAtFault(result)).containsExactlyInAnyOrder("fromAccountId", "toAccountId", "amountPaise");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{}                                              | name",
        "{\"name\": \"  \"}                              | name",
        "{\"name\": \"tab\\there\"}                      | name",
        "{\"name\": \"nul\\u0000\"}                      | name",
        "{\"name\": \"ok\", \"balancePaise\": 5}         | balancePaise",
        "{\"name\": {\"first\": \"Asha\"}}               | name"
    })
    void refusesInvalidAccounts(String json, String field) {
        MvcTestResult result = send("POST", "/accounts", json);
        refused(result, 400, "VALIDATION_FAILED");
        assertThat(fieldsAtFault(result)).containsExactly(field);
    }

    @Test
    void textHasAMaximumLength() {
        assertThat(send("POST", "/accounts", "{\"name\": \"%s\"}".formatted("अ".repeat(100)))).hasStatus(201);
        refused(send("POST", "/accounts", "{\"name\": \"%s\"}".formatted("a".repeat(101))), 400, "VALIDATION_FAILED");
        String longReference = transfer(from, to, 1).replace("}", ", \"reference\": \"" + "r".repeat(141) + "\"}");
        refused(send("POST", "/transfers", longReference), 400, "VALIDATION_FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.5", "1e2", "\"abc\"", "\"500\"", "\"\"", "null", "-1", "0", "99999999999999999999", "true"})
    void amountsMustBePositiveWholePaise(String amount) {
        MvcTestResult result = send("POST", "/deposits",
                "{\"accountId\": \"%s\", \"amountPaise\": %s}".formatted(to, amount));
        refused(result, 400, "VALIDATION_FAILED");
        assertThat(fieldsAtFault(result)).containsExactly("amountPaise");
        assertThat(ledger.balance(to)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[]", "null", "not json"})
    void theBodyMustBeAJsonObject(String json) {
        refused(send("POST", "/accounts", json), 400, "VALIDATION_FAILED");
    }

    @Test
    void aBodyCanHaveAtMost64Kilobytes() {
        String json = "{\"name\": \"Savings\"}";
        String largest = " ".repeat(64 * 1024 - json.length()) + json;
        assertThat(send("POST", "/accounts", largest)).hasStatus(201);
        refused(send("POST", "/accounts", " " + largest), 413, "REQUEST_TOO_LARGE");
        // Passes the limit in the middle of a value
        refused(send("POST", "/accounts", "{\"name\": \"" + "a".repeat(70_000) + "\"}"), 413, "REQUEST_TOO_LARGE");
    }

    // Errors that come before any controller

    @Test
    void wrongPathMethodOrContentType() {
        refused(send("GET", "/nothing-here", null), 404, "NOT_FOUND");
        refused(send("DELETE", "/accounts/" + from, null), 405, "METHOD_NOT_ALLOWED");
        refused(mvc.post().uri("/api/v1/accounts").header("X-API-Key", ledger.customer.key())
                .contentType(MediaType.TEXT_PLAIN).content("name").exchange(), 415, "UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void aSuspiciousUrlGetsTheSameErrorFormat() {
        refused(mvc.get().uri(java.net.URI.create("/api/v1/accounts;x=1")).exchange(), 400, "VALIDATION_FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/html", "*/*"})
    void withoutCredentialsEveryClientGetsTheSameError(String accept) {
        refused(mvc.get().uri("/api/v1/accounts/" + from).header("Accept", accept).exchange(),
                401, "UNAUTHENTICATED");
    }

    // The docs

    @Test
    void theDocsListExactlyTheEndpointsThatExist() {
        assertThat(operations().keySet()).containsExactlyInAnyOrder(
                "post /api/v1/accounts", "get /api/v1/accounts/{id}", "get /api/v1/accounts/{id}/statement", "post /api/v1/accounts/{id}/freeze",
                "post /api/v1/accounts/{id}/unfreeze", "post /api/v1/accounts/{id}/close",
                "post /api/v1/holds", "post /api/v1/holds/{id}/capture", "post /api/v1/holds/{id}/release",
                "post /api/v1/transfers/{id}/reverse", "post /api/v1/deposits", "post /api/v1/transfers", "get /api/v1/transfers/{id}",
                "post /api/v1/admin/reconciliation", "get /api/v1/admin/reconciliation/latest");
    }

    @Test
    void theDocsDescribeEveryEndpointAndItsErrors() {
        operations().forEach((name, operation) -> {
            assertThat(operation).as(name).containsKey("summary");
            Map<String, Object> responses = map(operation.get("responses"));
            assertThat(responses).as(name).containsKeys("401", "429");
            // Reconciliation takes no input, so there is nothing to be invalid.
            assertThat(name.contains("/admin/reconciliation") || responses.containsKey("400")).as(name).isTrue();
            assertThat(name.equals("post /api/v1/accounts") || responses.containsKey("403")).as(name).isTrue();
            assertThat(map(responses.get("401"))).as(name).containsEntry("description", "UNAUTHENTICATED");
            if (operation.get("parameters") instanceof List<?> parameters) {
                assertThat(parameters).as(name + " must not show the signed-in client")
                        .extracting(parameter -> map(parameter).get("name")).isSubsetOf("id", "Idempotency-Key", "cursor", "limit", "from", "to");
            }
        });
        Map<String, Object> transfer = map(operations().get("post /api/v1/transfers").get("responses"));
        assertThat(map(transfer.get("422"))).containsEntry("description", "INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE");
        List<String> codes = JsonPath.read(body(docs()), "$.components.schemas.Problem.properties.code.enum");
        assertThat(codes).hasSameSizeAs(ErrorCode.values());
    }

    @Test
    void swaggerUiIsPublic() {
        assertThat(mvc.get().uri("/swagger-ui")).hasStatus3xxRedirection()
                .hasRedirectedUrl("/swagger-ui/index.html");
        assertThat(mvc.get().uri("/swagger-ui/index.html")).hasStatus(200);
    }

    private Map<String, Map<String, Object>> operations() {
        Map<String, Object> paths = JsonPath.read(body(docs()), "$.paths");
        Map<String, Map<String, Object>> operations = new java.util.TreeMap<>();
        paths.forEach((path, methods) -> map(methods).forEach(
                (method, operation) -> operations.put(method + " " + path, map(operation))));
        return operations;
    }

    private MvcTestResult docs() {
        MvcTestResult docs = mvc.get().uri("/v3/api-docs").exchange();
        assertThat(docs).hasStatus(200);
        return docs;
    }

    private MvcTestResult send(String method, String path, String json) {
        var request = mvc.method(HttpMethod.valueOf(method)).uri("/api/v1" + path)
                .header("X-API-Key", ledger.keyFor(path)).header("Idempotency-Key", UUID.randomUUID());
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return request.exchange();
    }

    private static String transfer(Object from, Object to, long amount) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %d}".formatted(from, to, amount);
    }

    private static String deposit(Object account, long amount) {
        return "{\"accountId\": \"%s\", \"amountPaise\": %d}".formatted(account, amount);
    }

    private static void refused(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        Map<String, Object> problem = JsonPath.read(body(result), "$");
        assertThat(problem).containsEntry("status", status).containsEntry("code", code)
                .containsKeys("title", "detail");
    }

    private static List<String> fieldsAtFault(MvcTestResult result) {
        return new ArrayList<>(JsonPath.<List<String>>read(body(result), "$.errors[*].field"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object json) {
        return (Map<String, Object>) json;
    }

    private static String body(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
