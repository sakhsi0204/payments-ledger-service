package com.sakshigautam.ledger.transfer;

import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.account.AccountLocks;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.posting.PostedTransaction;
import com.sakshigautam.ledger.posting.PostingService;
import com.sakshigautam.ledger.posting.TransactionType;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Transfers between customer accounts, and deposits from External funding. */
@Service
public class TransferService {

    private final AccountLocks locks;
    private final PostingService posting;
    private final LedgerProperties limits;

    TransferService(AccountLocks locks, PostingService posting, LedgerProperties limits) {
        this.locks = locks;
        this.posting = posting;
        this.limits = limits;
    }

    @Transactional
    public PostedTransaction transfer(UUID fromId, UUID toId, long amountPaise, String reference) {
        requirePositive(amountPaise);
        if (amountPaise > limits.maxTransferPaise()) {
            throw invalid("One transfer can move at most " + limits.maxTransferPaise() + " paise");
        }
        if (fromId.equals(toId)) {
            throw invalid("An account can't transfer to itself");
        }
        Map<UUID, Account> accounts = locks.lockCustomers(Set.of(fromId, toId));
        return posting.move(TransactionType.TRANSFER, EventType.TransferPosted,
                accounts.get(fromId), accounts.get(toId), amountPaise, reference, fromId);
    }

    @Transactional
    public PostedTransaction deposit(UUID accountId, long amountPaise, String reference) {
        requirePositive(amountPaise);
        if (accountId.equals(Account.EXTERNAL_FUNDING)) {
            throw invalid("External funding can't receive a deposit");
        }
        Map<UUID, Account> accounts = locks.lock(Set.of(Account.EXTERNAL_FUNDING, accountId));
        return posting.move(TransactionType.DEPOSIT, EventType.DepositPosted,
                accounts.get(Account.EXTERNAL_FUNDING), accounts.get(accountId), amountPaise, reference, accountId);
    }

    @Transactional(readOnly = true)
    public PostedTransaction getTransfer(UUID id) {
        return posting.find(id, TransactionType.TRANSFER).orElseThrow(
                () -> new LedgerException(ErrorCode.NOT_FOUND, "Transfer " + id + " doesn't exist"));
    }

    private static void requirePositive(long amountPaise) {
        if (amountPaise <= 0) {
            throw invalid("The amount must be more than zero");
        }
    }

    private static LedgerException invalid(String message) {
        return new LedgerException(ErrorCode.VALIDATION_FAILED, message);
    }
}
