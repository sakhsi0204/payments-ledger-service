package com.sakshigautam.ledger.hold;

import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.account.AccountLocks;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.posting.PostingService;
import com.sakshigautam.ledger.posting.TransactionType;
import com.sakshigautam.ledger.security.CurrentClient;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reserving money and what becomes of it. Every change to a hold happens while its account is
 * locked, and the hold is read only after that, so two requests can't both end the same hold. With
 * optimistic locking the account's version does the same job, because ending a hold changes the account.
 */
@Service
public class HoldService {

    private final HoldRepository holds;
    private final AccountLocks locks;
    private final PostingService posting;
    private final LedgerProperties limits;

    HoldService(HoldRepository holds, AccountLocks locks, PostingService posting, LedgerProperties limits) {
        this.holds = holds;
        this.locks = locks;
        this.posting = posting;
        this.limits = limits;
    }

    @Transactional
    Hold create(CurrentClient client, UUID accountId, UUID destinationId, long amountPaise, String reference) {
        if (amountPaise <= 0 || amountPaise > limits.maxTransferPaise()) {
            throw invalid("A hold must be between 1 and " + limits.maxTransferPaise() + " paise");
        }
        if (accountId.equals(destinationId)) {
            throw invalid("A hold needs two different accounts");
        }
        Map<UUID, Account> locked = locks.lockCustomers(Set.of(accountId, destinationId));
        Account account = locked.get(accountId);
        requireOwner(client, account);
        locked.get(destinationId).requireActive();
        account.reserve(amountPaise);

        Hold hold = holds.save(new Hold(accountId, destinationId, amountPaise,
                now(), Duration.ofDays(limits.holdExpiryDays())));
        posting.recordHoldChange(TransactionType.HOLD, EventType.HoldCreated, hold.getId(),
                List.of(accountId, destinationId), amountPaise, reference);
        return hold;
    }

    /** Pays the destination account and frees whatever isn't captured. */
    @Transactional
    Hold capture(CurrentClient client, UUID holdId, Long amountPaise) {
        HoldRepository.Accounts ids = accountsOf(holdId);
        Map<UUID, Account> locked = locks.lockCustomers(Set.of(ids.accountId(), ids.destinationAccountId()));
        Account account = locked.get(ids.accountId());
        requireOwner(client, account);

        Hold hold = holds.findById(holdId).orElseThrow();
        long captured = amountPaise == null ? hold.getAmountPaise() : amountPaise;
        hold.capture(captured, now());
        account.unreserve(hold.getAmountPaise());
        posting.captureHold(holdId, account, locked.get(ids.destinationAccountId()), captured);
        return hold;
    }

    @Transactional
    Hold release(CurrentClient client, UUID holdId) {
        Account account = lockAccountOf(holdId);
        requireOwner(client, account);
        Hold hold = holds.findById(holdId).orElseThrow();
        hold.release();
        free(hold, account);
        return hold;
    }

    /** Releases a hold that is past its expiry time; does nothing if it has ended in the meantime. */
    @Transactional
    void expire(UUID holdId) {
        Account account = lockAccountOf(holdId);
        Hold hold = holds.findById(holdId).orElseThrow();
        if (hold.isActive() && hold.isDue(now())) {
            hold.expire();
            free(hold, account);
        }
    }

    @Transactional(readOnly = true)
    List<UUID> findDue(int limit) {
        return holds.findDue(now(), Limit.of(limit));
    }

    private void free(Hold hold, Account account) {
        account.unreserve(hold.getAmountPaise());
        posting.recordHoldChange(TransactionType.RELEASE, EventType.HoldReleased, hold.getId(),
                List.of(hold.getAccountId(), hold.getDestinationAccountId()), hold.getAmountPaise(), null);
    }

    private Account lockAccountOf(UUID holdId) {
        UUID accountId = accountsOf(holdId).accountId();
        return locks.lockCustomers(Set.of(accountId)).get(accountId);
    }

    private HoldRepository.Accounts accountsOf(UUID holdId) {
        return holds.findAccounts(holdId).orElseThrow(
                () -> new LedgerException(ErrorCode.NOT_FOUND, "Hold " + holdId + " doesn't exist"));
    }

    private static void requireOwner(CurrentClient client, Account account) {
        if (!account.isOwnedBy(client)) {
            throw new LedgerException(ErrorCode.FORBIDDEN,
                    "Account " + account.getId() + " belongs to another client");
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);   // PostgreSQL's precision
    }

    private static LedgerException invalid(String message) {
        return new LedgerException(ErrorCode.VALIDATION_FAILED, message);
    }
}
