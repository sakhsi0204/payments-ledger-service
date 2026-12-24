package com.sakshigautam.ledger.account;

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
    public Account create(UUID ownerClientId, String name) {
        return accounts.save(Account.customer(ownerClientId, name));
    }

    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return accounts.findById(id).filter(Account::isCustomer).orElseThrow(() -> AccountLocks.notFound(id));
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
