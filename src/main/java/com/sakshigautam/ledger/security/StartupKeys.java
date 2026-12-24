package com.sakshigautam.ledger.security;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the admin and the demo client from environment variables when the app starts. Changing a
 * variable and restarting replaces that key.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)   // the live demo gives the demo client its accounts after this
class StartupKeys implements ApplicationRunner {

    static final CurrentClient ADMIN =
            new CurrentClient(UUID.fromString("00000000-0000-0000-0000-0000000000a1"), ClientRole.ADMIN);
    static final CurrentClient DEMO =
            new CurrentClient(UUID.fromString("00000000-0000-0000-0000-0000000000c1"), ClientRole.CLIENT);

    private static final Logger log = LoggerFactory.getLogger(StartupKeys.class);

    private final ApiKeys keys;
    private final String adminKey;
    private final String demoKey;

    StartupKeys(ApiKeys keys, @Value("${ADMIN_API_KEY:}") String adminKey,
            @Value("${DEMO_API_KEY:}") String demoKey) {
        this.keys = keys;
        this.adminKey = adminKey.strip();
        this.demoKey = demoKey.strip();
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        if (!adminKey.isEmpty() && adminKey.equals(demoKey)) {
            throw new IllegalStateException("ADMIN_API_KEY and DEMO_API_KEY must be different");
        }
        save(ADMIN, "Admin", "ADMIN_API_KEY", adminKey);
        save(DEMO, "Demo client", "DEMO_API_KEY", demoKey);
    }

    private void save(CurrentClient client, String name, String variable, String key) {
        if (key.isEmpty()) {
            log.warn("{} is not set, so its API key was not created or changed", variable);
        } else {
            keys.save(client, name, key);
        }
    }
}
