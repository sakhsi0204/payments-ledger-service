package com.sakshigautam.ledger.account;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface AccountRepository extends JpaRepository<Account, UUID> {

    boolean existsByIdInAndOwnerClientId(Collection<UUID> ids, UUID ownerClientId);

    /** Row-locks the accounts, always in ascending ID order, until the transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id in :ids order by a.id")
    List<Account> lockInIdOrder(Collection<UUID> ids);

    /** Reads the accounts without locking them. The same order means updates can't deadlock either. */
    @Query("select a from Account a where a.id in :ids order by a.id")
    List<Account> readInIdOrder(Collection<UUID> ids);
}
