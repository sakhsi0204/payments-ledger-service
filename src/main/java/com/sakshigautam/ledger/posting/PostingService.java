package com.sakshigautam.ledger.posting;

import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.outbox.LedgerEvent;
import com.sakshigautam.ledger.outbox.Outbox;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only code that moves money. It writes the transaction, its entries, the new balances and the
 * outbox event together, inside the caller's database transaction: either all are saved or none.
 */
@Service
public class PostingService {

    private final LedgerTransactionRepository transactions;
    private final EntryRepository entries;
    private final Outbox outbox;

    PostingService(LedgerTransactionRepository transactions, EntryRepository entries, Outbox outbox) {
        this.transactions = transactions;
        this.entries = entries;
        this.outbox = outbox;
    }

    /**
     * Moves money from one account to another. Both must already be locked by this transaction.
     *
     * @param eventKey the account whose events must stay in order
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostedTransaction move(TransactionType type, EventType eventType, Account from, Account to,
            long amountPaise, String reference, UUID eventKey) {
        if (amountPaise <= 0 || from == to) {
            throw new IllegalArgumentException("A movement needs a positive amount and two different accounts");
        }
        from.apply(-amountPaise);
        to.apply(amountPaise);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);   // PostgreSQL's precision
        UUID id = transactions.save(new LedgerTransaction(type, reference, now)).getId();
        entries.save(new Entry(id, from.getId(), -amountPaise, now));
        entries.save(new Entry(id, to.getId(), amountPaise, now));
        outbox.add(new LedgerEvent(eventType, id, List.of(from.getId(), to.getId()), amountPaise, now), eventKey);

        return new PostedTransaction(id, now, List.of(
                new PostedTransaction.Line(from.getId(), -amountPaise),
                new PostedTransaction.Line(to.getId(), amountPaise)));
    }

    @Transactional(readOnly = true)
    public Optional<PostedTransaction> find(UUID id, TransactionType type) {
        return transactions.findById(id)
                .filter(transaction -> transaction.getType() == type)
                .map(transaction -> new PostedTransaction(id, transaction.getCreatedAt(),
                        entries.findByTransactionIdOrderById(id).stream()
                                .map(entry -> new PostedTransaction.Line(entry.getAccountId(), entry.getAmountPaise()))
                                .toList()));
    }
}
