package com.sakshigautam.ledger.account;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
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
 */
@Component
public class AccountLocks {

    private final AccountRepository accounts;

    AccountLocks(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Account> lock(Set<UUID> ids) {
        Map<UUID, Account> locked = accounts.lockInIdOrder(ids).stream()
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
