package com.sakshigautam.ledger.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** What anyone can read about the running app: totals, and nothing about a client or an account. */
@IntegrationTest
class LiveNumbersIT {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Test
    void countsATransferWithoutNeedingAKey() throws Exception {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);
        int before = JsonPath.read(live(), "$.now.posted");

        assertThat(mvc.post().uri("/api/v1/transfers").header("X-API-Key", ledger.customer.key())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\":\"%s\",\"toAccountId\":\"%s\",\"amountPaise\":100}".formatted(from, to)))
                .hasStatus(201);

        String live = live();
        assertThat(JsonPath.<Integer>read(live, "$.now.posted")).isGreaterThan(before);
        assertThat(JsonPath.<String>read(live, "$.grafanaUrl")).isEqualTo("https://grafana.example/ledger");
        assertThat(live).doesNotContain(from.toString(), to.toString(), ledger.customer.key());
        assertThat(JsonPath.<Map<String, Object>>read(live, "$")).containsOnlyKeys("stepSeconds", "grafanaUrl", "now", "points");
    }

    @Test
    void isNotPartOfTheApiDescription() {
        assertThat(mvc.get().uri("/v3/api-docs")).bodyText().doesNotContain("/console/metrics");
    }

    private String live() throws Exception {
        return mvc.get().uri("/console/metrics").exchange().getResponse().getContentAsString();
    }
}
