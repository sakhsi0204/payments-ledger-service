package com.sakshigautam.ledger;

import static com.sakshigautam.ledger.common.ErrorCode.ACCOUNT_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.ALREADY_REVERSED;
import static com.sakshigautam.ledger.common.ErrorCode.BALANCE_NOT_ZERO;
import static com.sakshigautam.ledger.common.ErrorCode.HOLD_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.INSUFFICIENT_FUNDS;
import static com.sakshigautam.ledger.common.ErrorCode.VALIDATION_FAILED;

import com.sakshigautam.ledger.common.ErrorCode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The business rules of the README once more, as plain objects without a database. Random tests do the
 * same things here and in the real ledger, and expect the same outcome.
 *
 * <p>Each method returns every reason to refuse; if there is none, it makes the change. The ledger may
 * give any one of the reasons, because the README doesn't say which comes first.
 */
class LedgerModel {

    static final class Account {
        String status = "ACTIVE";
        long balance;
        long held;
        final List<Long> entries = new ArrayList<>();

        private boolean active() {
            return status.equals("ACTIVE");
        }

        private void add(long amount) {
            balance += amount;
            entries.add(amount);
        }
    }

    private record Transfer(Account from, Account to, long amount) {
    }

    private record Hold(Account from, Account to, long amount) {
    }

    final List<Account> accounts = new ArrayList<>();
    private final List<Transfer> transfers = new ArrayList<>();
    private final List<Hold> holds = new ArrayList<>();
    private final Set<Transfer> reversed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Set<Hold> ended = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    Set<ErrorCode> deposit(int account, long amount) {
        Account to = accounts.get(account);
        Set<ErrorCode> refusals = refusals();
        refuseIf(!to.active(), ACCOUNT_NOT_ACTIVE, refusals);
        if (refusals.isEmpty()) {
            to.add(amount);
        }
        return refusals;
    }

    Set<ErrorCode> transfer(int from, int to, long amount) {
        Transfer transfer = new Transfer(accounts.get(from), accounts.get(to), amount);
        Set<ErrorCode> refusals = whyNotSend(transfer.from, transfer.to, amount);
        if (refusals.isEmpty()) {
            send(transfer.from, transfer.to, amount);
            transfers.add(transfer);
        }
        return refusals;
    }

    Set<ErrorCode> reverse(int number) {
        Transfer transfer = transfers.get(number);
        Set<ErrorCode> refusals = whyNotSend(transfer.to, transfer.from, transfer.amount);
        refuseIf(reversed.contains(transfer), ALREADY_REVERSED, refusals);
        if (refusals.isEmpty()) {
            send(transfer.to, transfer.from, transfer.amount);
            reversed.add(transfer);
        }
        return refusals;
    }

    Set<ErrorCode> hold(int from, int to, long amount) {
        Hold hold = new Hold(accounts.get(from), accounts.get(to), amount);
        Set<ErrorCode> refusals = whyNotSend(hold.from, hold.to, amount);
        if (refusals.isEmpty()) {
            hold.from.held += amount;
            holds.add(hold);
        }
        return refusals;
    }

    Set<ErrorCode> capture(int number, long amount) {
        Hold hold = holds.get(number);
        Set<ErrorCode> refusals = refusals();
        refuseIf(ended.contains(hold), HOLD_NOT_ACTIVE, refusals);
        refuseIf(amount > hold.amount, VALIDATION_FAILED, refusals);
        refuseIf(!hold.from.active() || !hold.to.active(), ACCOUNT_NOT_ACTIVE, refusals);
        if (refusals.isEmpty()) {
            hold.from.held -= hold.amount;
            send(hold.from, hold.to, amount);
            ended.add(hold);
        }
        return refusals;
    }

    Set<ErrorCode> release(int number) {
        Hold hold = holds.get(number);
        Set<ErrorCode> refusals = refusals();
        refuseIf(ended.contains(hold), HOLD_NOT_ACTIVE, refusals);
        if (refusals.isEmpty()) {
            hold.from.held -= hold.amount;
            ended.add(hold);
        }
        return refusals;
    }

    Set<ErrorCode> setFrozen(int number, boolean frozen) {
        Account account = accounts.get(number);
        Set<ErrorCode> refusals = refusals();
        refuseIf(account.status.equals("CLOSED"), ACCOUNT_NOT_ACTIVE, refusals);
        if (refusals.isEmpty()) {
            account.status = frozen ? "FROZEN" : "ACTIVE";
        }
        return refusals;
    }

    Set<ErrorCode> close(int number) {
        Account account = accounts.get(number);
        Set<ErrorCode> refusals = refusals();
        refuseIf(account.balance != 0, BALANCE_NOT_ZERO, refusals);
        if (refusals.isEmpty()) {
            account.status = "CLOSED";
        }
        return refusals;
    }

    int transferCount() {
        return transfers.size();
    }

    int holdCount() {
        return holds.size();
    }

    private static Set<ErrorCode> whyNotSend(Account from, Account to, long amount) {
        Set<ErrorCode> refusals = refusals();
        refuseIf(from == to, VALIDATION_FAILED, refusals);
        refuseIf(!from.active() || !to.active(), ACCOUNT_NOT_ACTIVE, refusals);
        refuseIf(amount > from.balance - from.held, INSUFFICIENT_FUNDS, refusals);
        return refusals;
    }

    private static void send(Account from, Account to, long amount) {
        from.add(-amount);
        to.add(amount);
    }

    private static Set<ErrorCode> refusals() {
        return EnumSet.noneOf(ErrorCode.class);
    }

    private static void refuseIf(boolean refused, ErrorCode reason, Set<ErrorCode> refusals) {
        if (refused) {
            refusals.add(reason);
        }
    }
}
