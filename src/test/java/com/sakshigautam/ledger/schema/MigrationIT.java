package com.sakshigautam.ledger.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.IntegrationTest;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** The migrations build the schema from an empty database, and running them again changes nothing. */
@IntegrationTest
class MigrationIT {

    @Autowired
    Flyway flyway;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void everyMigrationIsApplied() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void migratingAgainDoesNothing() {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    @Test
    void createsTheExternalFundingAccount() {
        Map<String, Object> account = jdbc.queryForMap(
                "select * from accounts where id = '00000000-0000-0000-0000-000000000001'");

        assertThat(account)
                .containsEntry("name", "External funding")
                .containsEntry("kind", "SYSTEM")
                .containsEntry("status", "ACTIVE")
                .containsEntry("owner_client_id", null);
    }

    @Test
    void storesEveryAmountAsWholePaise() {
        assertThat(jdbc.queryForList("""
                select distinct data_type from information_schema.columns
                where table_schema = 'public' and column_name like '%\\_paise'""", String.class))
                .containsExactly("bigint");
        assertThat(jdbc.queryForList("""
                select table_name || '.' || column_name from information_schema.columns
                where table_schema = 'public' and data_type in ('real', 'double precision', 'numeric', 'money')""",
                String.class)).isEmpty();
    }
}
