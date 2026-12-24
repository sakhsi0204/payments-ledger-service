package com.sakshigautam.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** The live demo's setup: no Kafka, and the background job running as it does in production. */
@IntegrationTest
@TestPropertySource(properties = {"ledger.event-publisher=in-process", "ledger.outbox-poll=100ms"})
@Import(InProcessPublisherIT.Listener.class)
@DirtiesContext   // this app is used only here, so stop it and its containers right away
class InProcessPublisherIT {

    @TestComponent
    static class Listener {
        final List<EventMessage> received = new CopyOnWriteArrayList<>();
        private boolean failedOnce;

        @EventListener
        void on(EventMessage event) {
            if (!failedOnce) {
                failedOnce = true;
                throw new IllegalStateException("not this time");
            }
            received.add(event);
        }
    }

    @Autowired
    Listener listener;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    EventSender sender;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void theJobDeliversEventsAndTriesAgainAfterAFailure() {
        assertThat(sender).isInstanceOf(InProcessEventSender.class);
        UUID account = ledger.accountWith(500);

        await().atMost(Duration.ofSeconds(10)).until(() -> !listener.received.isEmpty());

        assertThat(listener.received).singleElement().satisfies(event -> {
            assertThat(event.key()).isEqualTo(account.toString());
            assertThat(JsonPath.<Integer>read(event.json(), "$.amountPaise")).isEqualTo(500);
        });
        // The notifications listener works without Kafka too, and the second delivery adds nothing.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForList(
                "select message from notifications where account_id = ?", String.class, account))
                .containsExactly("₹5.00 was added to your account"));
    }
}
