package com.sakshigautam.ledger.posting;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface LedgerTransactionRepository extends JpaRepository<LedgerTransaction, UUID> {

    boolean existsByReversesId(UUID reversesId);
}
