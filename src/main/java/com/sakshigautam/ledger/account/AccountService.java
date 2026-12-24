package com.sakshigautam.ledger.account;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.security.CurrentClient;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private final AccountRepository accounts;
    private final AccountLocks locks;

    AccountService(AccountRepository accounts, AccountLocks locks) {
        this.accounts = accounts;
        this.locks = locks;
    }

    @Transactional
    public Account create(CurrentClient owner, String name) {
        return accounts.save(Account.customer(owner.id(), name));
    }

    /** Clients see only their own accounts; admins see every customer account. */
    @Transactional(readOnly = true)
    public Account get(CurrentClient client, UUID id) {
        Account account = accounts.findById(id).filter(Account::isCustomer)
                .orElseThrow(() -> AccountLocks.notFound(id));
        if (!client.isAdmin() && !account.isOwnedBy(client)) {
            throw new LedgerException(ErrorCode.FORBIDDEN, "Account " + id + " belongs to another client");
        }
        return account;
    }

    @Transactional(readOnly = true)
    public boolean ownsAny(CurrentClient client, Collection<UUID> ids) {
        return accounts.existsByIdInAndOwnerClientId(ids, client.id());
    }

    @Transactional
    public Account freeze(UUID id) {
        return change(id, Account::freeze);
    }

    @Transactional
    public Account unfreeze(UUID id) {
        return change(id, Account::unfreeze);
    }

    @Transactional
    public Account close(UUID id) {
        return change(id, Account::close);
    }

    private Account change(UUID id, Consumer<Account> change) {
        Account account = locks.lockCustomers(Set.of(id)).get(id);
        change.accept(account);
        return account;
    }
}
