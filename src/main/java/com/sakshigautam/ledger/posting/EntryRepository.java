package com.sakshigautam.ledger.posting;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface EntryRepository extends JpaRepository<Entry, Long> {

    List<Entry> findByTransactionIdOrderById(UUID transactionId);
}
