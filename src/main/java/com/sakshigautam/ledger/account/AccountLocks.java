package com.sakshigautam.ledger.account;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.common.LockingStrategy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only way to load accounts that are about to change. Everything a transaction needs is locked
 * in one call and one order, so two opposite transfers wait for each other instead of deadlocking.
 *
 * <p>With optimistic locking nothing is locked here. Instead, saving a changed account fails if its
 * version is no longer the one read here, and ConflictRetry runs the transaction again. Callers follow
 * the same rule for both strategies: load the accounts first, then read whatever depends on them.
 */
@Component
public class AccountLocks {

    private final AccountRepository accounts;
    private final LockingStrategy strategy;

    AccountLocks(AccountRepository accounts, LedgerProperties settings) {
        this.accounts = accounts;
        this.strategy = settings.lockingStrategy();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Account> lock(Set<UUID> ids) {
        List<Account> found = switch (strategy) {
            case ROW -> accounts.lockInIdOrder(ids);
            case OPTIMISTIC -> accounts.readInIdOrder(ids);
        };
        Map<UUID, Account> locked = found.stream()
                .collect(Collectors.toMap(Account::getId, Function.identity()));
        for (UUID id : ids) {
            if (!locked.containsKey(id)) {
                throw notFound(id);
            }
        }
        return locked;
    }

    /** Like {@link #lock}, but system accounts count as not found: customers can't touch them. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Account> lockCustomers(Set<UUID> ids) {
        Map<UUID, Account> locked = lock(ids);
        locked.values().stream().filter(account -> !account.isCustomer()).findAny().ifPresent(account -> {
            throw notFound(account.getId());
        });
        return locked;
    }

    static LedgerException notFound(UUID id) {
        return new LedgerException(ErrorCode.NOT_FOUND, "Account " + id + " doesn't exist");
    }
}
