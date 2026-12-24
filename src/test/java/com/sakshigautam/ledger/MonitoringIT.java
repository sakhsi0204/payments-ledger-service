package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The metrics as Prometheus reads them, the dashboard that shows them, and the JSON logs. */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class MonitoringIT {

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

    @Test
    void transfersRefusalsAndRepeatsAreCounted() {
        double posted = metric("ledger_transfers_total{result=\"posted\"}");
        double refused = metric("ledger_transfers_total{result=\"refused\"}");
        double timed = metric("ledger_transfer_latency_seconds_count");
        double replays = metric("ledger_idempotent_replays_total");
        String key = UUID.randomUUID().toString();

        assertThat(transfer(100, key, "a")).hasStatus(201);
        assertThat(transfer(100, key, "b")).hasStatus(201).containsHeader("Idempotent-Replayed");
        assertThat(transfer(5_000, UUID.randomUUID().toString(), "c")).hasStatus(422);

        assertThat(metric("ledger_transfers_total{result=\"posted\"}")).isEqualTo(posted + 1);
        assertThat(metric("ledger_transfers_total{result=\"refused\"}")).isEqualTo(refused + 1);
        assertThat(metric("ledger_transfer_latency_seconds_count")).isEqualTo(timed + 2);
        assertThat(metric("ledger_idempotent_replays_total")).isEqualTo(replays + 1);
    }

    @Test
    void theDashboardShowsEveryLedgerMetricAndNoOthers() throws Exception {
        Set<String> exported = names("(?m)^# TYPE (ledger_\\w+)", scrape());
        // The longest value seen lately; the dashboard shows percentiles instead.
        exported.removeIf(name -> name.endsWith("_seconds_max"));

        Set<String> shown = names("(ledger_\\w+?)(?:_bucket)?\\b(?=[\\[{)])",
                Files.readString(Path.of("monitoring/grafana/dashboards/ledger.json")));

        assertThat(shown).isEqualTo(exported).hasSize(8);
    }

    @Test
    void logsAreJsonWithTheRequestAndClient(CapturedOutput output) {
        String requestId = "test-" + UUID.randomUUID();

        MvcTestResult result = transfer(100, UUID.randomUUID().toString(), requestId);

        assertThat(result).hasStatus(201).hasHeader("X-Request-Id", requestId);
        List<String> lines = output.getOut().lines().filter(line -> line.contains(requestId)).toList();
        assertThat(lines).hasSize(1);
        assertThat(JsonPath.<String>read(lines.getFirst(), "$.requestId")).isEqualTo(requestId);
        assertThat(JsonPath.<String>read(lines.getFirst(), "$.clientId")).isEqualTo(ledger.customer.client().id().toString());
        assertThat(JsonPath.<String>read(lines.getFirst(), "$.message")).startsWith("POST /api/v1/transfers -> 201 in ");
        assertThat(output.getAll()).doesNotContain(ledger.customer.key());
    }

    @Test
    void aRefusedRequestHasAnIdToo() {
        assertThat(mvc.get().uri("/api/v1/accounts/" + from)).hasStatus(401).containsHeader("X-Request-Id");
    }

    private MvcTestResult transfer(long amount, String key, String requestId) {
        return mvc.post().uri("/api/v1/transfers").header("X-API-Key", ledger.customer.key())
                .header("Idempotency-Key", key).header("X-Request-Id", requestId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": %d}".formatted(from, to, amount))
                .exchange();
    }

    private double metric(String name) {
        return scrape().lines().filter(line -> line.startsWith(name + " ")).findFirst()
                .map(line -> Double.parseDouble(line.substring(name.length() + 1))).orElseThrow();
    }

    private String scrape() {
        try {
            return mvc.get().uri("/actuator/prometheus").header("X-API-Key", ledger.admin.key()).exchange()
                    .getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Set<String> names(String pattern, String text) {
        Set<String> names = new TreeSet<>();
        Pattern.compile(pattern).matcher(text).results().map((MatchResult match) -> match.group(1)).forEach(names::add);
        return names;
    }
}
