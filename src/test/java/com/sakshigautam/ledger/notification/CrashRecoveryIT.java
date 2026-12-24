package com.sakshigautam.ledger.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerApplication;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.transfer.TransferService;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Runs the app as a separate process, kills it in the middle of its work with no chance to clean up,
 * and starts it again. Every transfer must end up with exactly one notification.
 */
@IntegrationTest
class CrashRecoveryIT {

    private static final int TRANSFERS = 1_500;

    @Autowired
    PostgreSQLContainer database;

    @Autowired
    KafkaContainer broker;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcTemplate jdbc;

    private final List<Process> apps = new ArrayList<>();

    /** The app inside this test must not do the work of the one that is killed. */
    @BeforeEach
    void stopTheConsumerInThisProcess() {
        listeners.stop();
    }

    @AfterEach
    void cleanUp() {
        apps.forEach(Process::destroyForcibly);
        listeners.start();
    }

    @Test
    void aKilledAppLosesAndRepeatsNothing() throws Exception {
        List<UUID> senders = Stream.generate(() -> ledger.accountWith(TRANSFERS)).limit(3).toList();
        UUID receiver = ledger.accountWith(0);
        jdbc.update("update outbox_events set published_at = now() where published_at is null and dead_lettered_at is null");
        for (int i = 0; i < TRANSFERS; i++) {
            transfers.transfer(ledger.customer.client(), senders.get(i % 3), receiver, 1, null);
        }

        Process first = startApp("first");
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(20)).until(() -> {
            assertThat(first.isAlive()).as("see target/crash-test-first.log").isTrue();
            return notified(receiver) >= 100;
        });
        first.destroyForcibly().waitFor();   // kill -9

        long sentBefore = sent(receiver);
        long notifiedBefore = notified(receiver);
        System.out.printf("Crash test: killed after %d of %d events were marked as sent and %d notified%n",
                sentBefore, TRANSFERS, notifiedBefore);
        assertThat(sentBefore).as("some events were committed but not published").isLessThan(TRANSFERS);

        startApp("second");
        await().atMost(Duration.ofSeconds(90)).until(() -> notified(receiver) >= TRANSFERS);

        assertThat(sent(receiver)).isEqualTo(TRANSFERS);
        assertThat(jdbc.queryForObject("""
                select count(*) from transactions t join entries e on e.transaction_id = t.id and e.account_id = ?
                join outbox_events o on o.transaction_id = t.id
                left join notifications n on n.event_id = o.id
                where n.message is distinct from 'You received ₹0.01' or n.account_id <> e.account_id""",
                Long.class, receiver)).as("transfers without their own notification").isZero();
        assertThat(notified(receiver)).as("notifications in total").isEqualTo(TRANSFERS);
        assertThat(ledger.balance(receiver)).isEqualTo(TRANSFERS);
        ledger.assertInvariantsHold();
    }

    private Process startApp(String name) throws IOException {
        Process app = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-cp", System.getProperty("java.class.path"), LedgerApplication.class.getName(),
                "--spring.profiles.active=test", "--server.port=0", "--ledger.outbox-poll=200ms",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                "--spring.kafka.bootstrap-servers=" + broker.getBootstrapServers())
                .redirectErrorStream(true).redirectOutput(new File("target/crash-test-" + name + ".log")).start();
        apps.add(app);
        return app;
    }

    private long notified(UUID account) {
        return jdbc.queryForObject("select count(*) from notifications where account_id = ?", Long.class, account);
    }

    private long sent(UUID receiver) {
        return jdbc.queryForObject("""
                select count(*) from outbox_events o join entries e on e.transaction_id = o.transaction_id
                where e.account_id = ? and o.published_at is not null""", Long.class, receiver);
    }
}
