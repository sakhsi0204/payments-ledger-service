package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.security.ApiKeys;
import com.sakshigautam.ledger.security.ClientRole;
import com.sakshigautam.ledger.security.CurrentClient;
import com.sakshigautam.ledger.transfer.TransferService;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/** Shared helpers for integration tests: funded accounts, and one check of the ledger's invariants. */
@TestComponent
public class LedgerFixture {

    public record Signed(CurrentClient client, String key) {
    }

    /** Owns every account made by {@link #accountWith}. */
    public final Signed customer;
    public final Signed admin;

    private final ApiKeys keys;
    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final TransferService transfers;
    private final ConflictRetry retry;

    LedgerFixture(ApiKeys keys, JdbcTemplate jdbc, AccountService accounts, TransferService transfers,
            ConflictRetry retry) {
        this.retry = retry;
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.transfers = transfers;
        this.keys = keys;
        this.customer = newClient(ClientRole.CLIENT);
        this.admin = newClient(ClientRole.ADMIN);
    }

    /** A new client that can sign in with the returned key. */
    public Signed newClient(ClientRole role) {
        Signed signed = new Signed(new CurrentClient(UUID.randomUUID(), role), UUID.randomUUID() + "-test");
        keys.save(signed.client(), "Test", signed.key());
        return signed;
    }

    /** The key that suits an endpoint: the admin's for admin endpoints, otherwise the customer's. */
    public String keyFor(String path) {
        return path.matches("/deposits|/accounts/[^/]+/(freeze|unfreeze|close)|/transfers/[^/]+/reverse") ? admin.key() : customer.key();
    }

    /** An account of {@link #customer}. */
    public UUID accountWith(long paise) {
        UUID id = accounts.create(customer.client(), "Test account").getId();
        if (paise > 0) {
            transfers.deposit(id, paise, null);
        }
        return id;
    }

    /**
     * Calls a service the way the API does, and like a patient client sends the request again when
     * optimistic locking gives up. Concurrent tests use it to get a final answer with either strategy.
     */
    public <T> T settle(Supplier<T> request) {
        while (true) {
            try {
                return retry.run(request);
            } catch (LedgerException exception) {
                if (exception.code() != ErrorCode.CONCURRENT_UPDATE) {
                    throw exception;
                }
            }
        }
    }

    public long balance(UUID account) {
        return jdbc.queryForObject("select balance_paise from accounts where id = ?", Long.class, account);
    }

    public long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    /** Invariants 1-4 and 7, and the held amounts, over the whole database, straight from the tables. Each query lists violations. */
    public void assertInvariantsHold() {
        none("1: every transaction has entries that sum to zero", """
                select t.id from transactions t left join entries e on e.transaction_id = t.id
                where t.type not in ('HOLD', 'RELEASE')
                group by t.id having count(e.id) < 2 or sum(e.amount_paise) <> 0""");
        none("2: all entries sum to zero",
                "select sum(amount_paise) from entries having sum(amount_paise) <> 0");
        none("3: each cached balance equals the sum of its entries", """
                select a.id from accounts a left join entries e on e.account_id = a.id
                group by a.id having a.balance_paise <> coalesce(sum(e.amount_paise), 0)""");
        none("each entry records the balance right after it", """
                select id from (select id, balance_after_paise,
                    sum(amount_paise) over (partition by account_id order by id) as balance from entries) e
                where balance_after_paise <> balance""");
        none("4: no customer account is below zero",
                "select id from accounts where kind = 'CUSTOMER' and balance_paise - held_paise < 0");
        none("each cached held amount equals the sum of the active holds", """
                select a.id from accounts a left join holds h on h.account_id = a.id and h.status = 'ACTIVE'
                group by a.id having a.held_paise <> coalesce(sum(h.amount_paise), 0)""");
        none("7: every transaction has exactly one event", """
                select t.id from transactions t left join outbox_events o on o.transaction_id = t.id
                group by t.id having count(o.id) <> 1""");
    }

    private void none(String invariant, String violations) {
        assertThat(jdbc.queryForList(violations)).as("Invariant " + invariant).isEmpty();
    }
}
