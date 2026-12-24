package com.sakshigautam.ledger.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sakshigautam.ledger.IntegrationTest;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** The database refuses bad data even if the app gets it wrong. Each test is rolled back. */
@IntegrationTest
@Transactional
class SchemaRulesIT {

    static final UUID EXTERNAL_FUNDING = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired
    JdbcTemplate jdbc;

    UUID client;
    UUID account;

    @BeforeEach
    void createClientAndAccount() {
        client = UUID.randomUUID();
        jdbc.update("insert into api_clients (id, name, key_hash, role) values (?, 'Test', ?, 'CLIENT')",
                client, randomHash());
        account = UUID.randomUUID();
        jdbc.update("insert into accounts (id, owner_client_id, name, kind) values (?, ?, 'Savings', 'CUSTOMER')",
                account, client);
    }

    // Accounts

    @Test
    void customerAccountCannotGoBelowZero() {
        refused("accounts_available_not_negative", () -> setBalance(account, -1, 0));
    }

    @Test
    void heldMoneyCannotExceedTheBalance() {
        setBalance(account, 100, 100);
        refused("accounts_available_not_negative", () -> setBalance(account, 100, 101));
    }

    @Test
    void externalFundingMayGoBelowZero() {
        setBalance(EXTERNAL_FUNDING, -500_000, 0);
        assertThat(jdbc.queryForObject("select balance_paise from accounts where id = ?", Long.class,
                EXTERNAL_FUNDING)).isEqualTo(-500_000);
    }

    @Test
    void thereIsOnlyOneSystemAccount() {
        refused("accounts_single_system_account", () -> jdbc.update(
                "insert into accounts (id, name, kind) values (?, 'Second', 'SYSTEM')", UUID.randomUUID()));
    }

    @Test
    void customerAccountNeedsAnOwner() {
        refused("accounts_owner_matches_kind", () -> jdbc.update(
                "insert into accounts (id, name, kind) values (?, 'Nobody''s', 'CUSTOMER')", UUID.randomUUID()));
    }

    @Test
    void accountWithMoneyCannotBeClosed() {
        setBalance(account, 1, 0);
        refused("accounts_closed_is_empty",
                () -> jdbc.update("update accounts set status = 'CLOSED' where id = ?", account));
    }

    // Transactions and entries

    @Test
    void aTransactionCanBeReversedOnlyOnce() {
        UUID original = insertTransaction("TRANSFER", null);
        insertTransaction("REVERSAL", original);
        refused("transactions_reversed_once", () -> insertTransaction("REVERSAL", original));
    }

    @Test
    void aReversalMustNameItsOriginal() {
        refused("transactions_reversal_names_original", () -> insertTransaction("REVERSAL", null));
    }

    @Test
    void anEntryCannotBeZero() {
        UUID transaction = insertTransaction("TRANSFER", null);
        refused("entries_amount_not_zero", () -> insertEntry(transaction, 0));
    }

    @Test
    void anAccountAppearsOnceInATransaction() {
        UUID transaction = insertTransaction("TRANSFER", null);
        insertEntry(transaction, 100);
        refused("entries_one_line_per_account", () -> insertEntry(transaction, 100));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "update entries set amount_paise = 1",
        "delete from entries",
        "truncate entries",
        "update transactions set reference = 'changed'",
        "delete from transactions",
        "truncate transactions cascade"
    })
    void historyCannotBeChanged(String statement) {
        insertEntry(insertTransaction("TRANSFER", null), 100);
        refused("rows are permanent", () -> jdbc.execute(statement));
    }

    // Outbox and API keys

    @Test
    void aTransactionHasAtMostOneEvent() {
        UUID transaction = insertTransaction("TRANSFER", null);
        insertEvent(transaction);
        refused("outbox_events_one_per_transaction", () -> insertEvent(transaction));
    }

    @Test
    void anEventIsEitherSentOrADeadLetter() {
        insertEvent(insertTransaction("TRANSFER", null));
        jdbc.update("update outbox_events set published_at = now() where aggregate_id = ?", account);
        refused("outbox_events_sent_or_dead_lettered", () -> jdbc.update(
                "update outbox_events set dead_lettered_at = now() where aggregate_id = ?", account));
    }

    @Test
    void anApiKeyIsStoredOnlyAsAHash() {
        refused("api_clients_key_hash_is_sha256", () -> jdbc.update(
                "insert into api_clients (id, name, key_hash, role) values (?, 'Test', 'a-plain-key', 'CLIENT')",
                UUID.randomUUID()));
    }

    private static void refused(String rule, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(DataAccessException.class).hasMessageContaining(rule);
    }

    private void setBalance(UUID id, long balance, long held) {
        jdbc.update("update accounts set balance_paise = ?, held_paise = ? where id = ?", balance, held, id);
    }

    private UUID insertTransaction(String type, UUID reverses) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into transactions (id, type, reverses_id) values (?, ?, ?)", id, type, reverses);
        return id;
    }

    private void insertEntry(UUID transaction, long amount) {
        jdbc.update("insert into entries (transaction_id, account_id, amount_paise, balance_after_paise) values (?, ?, ?, 0)",
                transaction, account, amount);
    }

    private void insertEvent(UUID transaction) {
        jdbc.update("""
                insert into outbox_events (transaction_id, event_type, aggregate_id, payload)
                values (?, 'TransferPosted', ?, '{}')""", transaction, account);
    }

    private static String randomHash() {
        return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
    }
}
