package com.sakshigautam.ledger.hold;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface HoldRepository extends JpaRepository<Hold, UUID> {

    /** The accounts of a hold. They never change, so they can be read before anything is locked. */
    record Accounts(UUID accountId, UUID destinationAccountId) {
    }

    @Query("select new com.sakshigautam.ledger.hold.HoldRepository$Accounts(h.accountId, h.destinationAccountId) "
            + "from Hold h where h.id = :id")
    Optional<Accounts> findAccounts(UUID id);

    @Query("select h.id from Hold h where h.status = ACTIVE and h.expiresAt <= :now order by h.expiresAt")
    List<UUID> findDue(Instant now, Limit limit);
}
