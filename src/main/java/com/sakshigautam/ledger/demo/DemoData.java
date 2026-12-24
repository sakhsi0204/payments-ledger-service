package com.sakshigautam.ledger.demo;

import com.sakshigautam.ledger.transfer.TransferService;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The live demo's sample accounts. They always have the same IDs, so the instructions can name them.
 * Visitors share them, so each start fills them up again, with ordinary deposits.
 */
@Component
@Profile("demo")
class DemoData implements ApplicationRunner {

    record Sample(UUID id, String name, long balancePaise) {
    }

    static final List<Sample> SAMPLES = List.of(
            new Sample(UUID.fromString("00000000-0000-0000-0000-00000000a5a1"), "Asha", 50_000_00),
            new Sample(UUID.fromString("00000000-0000-0000-0000-00000000a5a2"), "Ravi", 20_000_00),
            new Sample(UUID.fromString("00000000-0000-0000-0000-00000000a5a3"), "Chai shop", 1_000_00));

    private static final UUID DEMO_CLIENT = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    private final JdbcClient jdbc;
    private final TransferService transfers;

    DemoData(JdbcClient jdbc, TransferService transfers) {
        this.jdbc = jdbc;
        this.transfers = transfers;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        if (jdbc.sql("select 1 from api_clients where id = ?").param(DEMO_CLIENT).query().listOfRows().isEmpty()) {
            throw new IllegalStateException("The demo needs DEMO_API_KEY");
        }
        for (Sample sample : SAMPLES) {
            jdbc.sql("insert into accounts (id, owner_client_id, name, kind) values (?, ?, ?, 'CUSTOMER') on conflict do nothing")
                    .params(sample.id(), DEMO_CLIENT, sample.name()).update();
            // No row if an admin froze or closed it: it is then left alone.
            jdbc.sql("select balance_paise from accounts where id = ? and status = 'ACTIVE'").param(sample.id())
                    .query(Long.class).optional()
                    .filter(balance -> balance < sample.balancePaise())
                    .ifPresent(balance -> transfers.deposit(sample.id(), sample.balancePaise() - balance, "Demo top-up"));
        }
    }
}
