package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.outbox.LedgerEvent;
import com.sakshigautam.ledger.outbox.Outbox;
import com.sakshigautam.ledger.posting.PostedTransaction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class TransferIT {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    Outbox outbox;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate inTransaction;

    @AfterEach
    void booksStillBalance() {
        ledger.assertInvariantsHold();
    }

    @Test
    void depositTakesMoneyFromExternalFunding() {
        UUID account = ledger.accountWith(0);
        long external = ledger.balance(Account.EXTERNAL_FUNDING);

        transfers.deposit(account, 500, "salary");

        assertThat(ledger.balance(account)).isEqualTo(500);
        assertThat(ledger.balance(Account.EXTERNAL_FUNDING)).isEqualTo(external - 500);
    }

    @Test
    void transferWritesTwoEntriesAndMovesTheBalances() {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);

        PostedTransaction posted = transfers.transfer(ledger.customer.client(), from, to, 300, "rent");

        assertThat(posted.lines()).containsExactly(
                new PostedTransaction.Line(from, -300), new PostedTransaction.Line(to, 300));
        assertThat(ledger.balance(from)).isEqualTo(700);
        assertThat(ledger.balance(to)).isEqualTo(300);
        assertThat(transfers.getTransfer(ledger.customer.client(), posted.id())).isEqualTo(posted);
    }

    @Test
    void transferSavesItsEvent() {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);

        UUID id = transfers.transfer(ledger.customer.client(), from, to, 300, null).id();

        Map<String, Object> event = jdbc.queryForMap("""
                select event_type, aggregate_id, published_at, attempts,
                       payload ->> 'transactionId' as transaction, payload ->> 'type' as type,
                       (payload ->> 'amountPaise')::bigint as amount, payload ->> 'schemaVersion' as version,
                       payload -> 'accountIds' ->> 0 as first, payload -> 'accountIds' ->> 1 as second
                from outbox_events where transaction_id = ?""", id);
        assertThat(event)
                .containsEntry("event_type", "TransferPosted").containsEntry("type", "TransferPosted")
                .containsEntry("aggregate_id", from).containsEntry("published_at", null).containsEntry("attempts", 0)
                .containsEntry("transaction", id.toString()).containsEntry("amount", 300L).containsEntry("version", "1")
                .containsEntry("first", from.toString()).containsEntry("second", to.toString());
    }

    @Test
    void refusedTransferLeavesNoTrace() {
        UUID from = ledger.accountWith(100);
        UUID to = ledger.accountWith(0);
        UUID frozen = ledger.accountWith(100);
        accounts.freeze(frozen);

        leavesNoTrace(() -> refused(ErrorCode.INSUFFICIENT_FUNDS, () -> transfers.transfer(ledger.customer.client(), from, to, 101, null)));
        leavesNoTrace(() -> refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> transfers.transfer(ledger.customer.client(), from, frozen, 1, null)));
        leavesNoTrace(() -> refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> transfers.transfer(ledger.customer.client(), frozen, to, 1, null)));
        leavesNoTrace(() -> refused(ErrorCode.NOT_FOUND, () -> transfers.transfer(ledger.customer.client(), from, UUID.randomUUID(), 1, null)));

        assertThat(ledger.balance(from)).isEqualTo(100);
        assertThat(ledger.balance(to)).isZero();
    }

    @Test
    void customersCannotTouchExternalFunding() {
        UUID account = ledger.accountWith(100);
        refused(ErrorCode.NOT_FOUND, () -> transfers.transfer(ledger.customer.client(), Account.EXTERNAL_FUNDING, account, 1, null));
        refused(ErrorCode.NOT_FOUND, () -> transfers.transfer(ledger.customer.client(), account, Account.EXTERNAL_FUNDING, 1, null));
        refused(ErrorCode.NOT_FOUND, () -> accounts.freeze(Account.EXTERNAL_FUNDING));
        refused(ErrorCode.NOT_FOUND, () -> accounts.get(ledger.admin.client(), Account.EXTERNAL_FUNDING));
    }

    @Test
    void aCrashBeforeCommitUndoesEntriesBalancesAndEventTogether() {
        UUID from = ledger.accountWith(100);
        UUID to = ledger.accountWith(0);

        leavesNoTrace(() -> assertThatThrownBy(() -> inTransaction.executeWithoutResult(status -> {
            transfers.transfer(ledger.customer.client(), from, to, 40, null);
            throw new IllegalStateException("crash");
        })).hasMessage("crash"));

        assertThat(ledger.balance(from)).isEqualTo(100);
        assertThat(ledger.balance(to)).isZero();
    }

    @Test
    void anEventCannotBeSavedOutsideAMoneyMovement() {
        LedgerEvent event = new LedgerEvent(EventType.TransferPosted, UUID.randomUUID(), null, null, List.of(), 1, Instant.now());
        assertThatThrownBy(() -> outbox.add(event, UUID.randomUUID()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private void leavesNoTrace(Runnable action) {
        long transactions = ledger.count("transactions");
        long entries = ledger.count("entries");
        long events = ledger.count("outbox_events");
        action.run();
        assertThat(ledger.count("transactions")).isEqualTo(transactions);
        assertThat(ledger.count("entries")).isEqualTo(entries);
        assertThat(ledger.count("outbox_events")).isEqualTo(events);
    }

    private static void refused(ErrorCode code, ThrowingCallable action) {
        assertThatExceptionOfType(LedgerException.class).isThrownBy(action)
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(code));
    }
}
