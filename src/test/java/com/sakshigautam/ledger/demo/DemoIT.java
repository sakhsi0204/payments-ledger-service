package com.sakshigautam.ledger.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.demo.DemoData.Sample;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The app as it runs in the live demo, seen by a visitor who has only the public key. */
@IntegrationTest
@ActiveProfiles({"test", "demo"})
@TestPropertySource(properties = {"DB_HOST=unused", "DB_PASSWORD=unused", "DB_SSL_MODE=disable",
        "DEMO_API_KEY=" + DemoIT.DEMO_KEY, "ledger.outbox-poll=1h"})
@DirtiesContext   // no other test uses this app, so stop it and its containers
class DemoIT {

    static final String DEMO_KEY = "public-demo-key-for-the-live-ledger";
    private static final Sample ASHA = DemoData.SAMPLES.get(0);
    private static final Sample RAVI = DemoData.SAMPLES.get(1);

    @Autowired
    MockMvcTester mvc;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    DemoData demoData;

    @Test
    void visitorsCanMakeATransferAndEachStartFillsTheAccountsUpAgain() {
        assertThat(balance(ASHA)).isEqualTo(ASHA.balancePaise());

        assertThat(mvc.post().uri("/api/v1/transfers").header("X-API-Key", DEMO_KEY)
                .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amountPaise\": 5000}"
                        .formatted(ASHA.id(), RAVI.id()))).hasStatus(201);
        assertThat(balance(ASHA)).isEqualTo(ASHA.balancePaise() - 5_000);
        assertThat(balance(RAVI)).isEqualTo(RAVI.balancePaise() + 5_000);

        demoData.run(null);
        assertThat(balance(ASHA)).isEqualTo(ASHA.balancePaise());
        assertThat(balance(RAVI)).isEqualTo(RAVI.balancePaise() + 5_000);

        long transactions = ledger.count("transactions");
        demoData.run(null);
        assertThat(ledger.count("transactions")).isEqualTo(transactions);
    }

    @Test
    void theDocsExplainWhatToTryAndUseHttpsBehindTheProxy() throws Exception {
        MvcTestResult docs = mvc.get().uri("/v3/api-docs").header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "demo.example").exchange();

        assertThat(docs).hasStatus(200);
        String json = docs.getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(json, "$.info.description"))
                .contains(DEMO_KEY, ASHA.id().toString(), RAVI.id().toString());
        assertThat(JsonPath.<String>read(json, "$.info.x-demo.key")).isEqualTo(DEMO_KEY);
        assertThat(JsonPath.<String>read(json, "$.info.x-demo.accounts[0].id")).isEqualTo(ASHA.id().toString());
        assertThat(JsonPath.<String>read(json, "$.servers[0].url")).startsWith("https://demo.example");
    }

    private long balance(Sample sample) {
        return ledger.balance(sample.id());
    }
}
