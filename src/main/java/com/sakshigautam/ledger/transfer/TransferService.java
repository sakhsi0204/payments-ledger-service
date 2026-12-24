package com.sakshigautam.ledger.transfer;

import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.account.AccountLocks;
import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.posting.PostedTransaction;
import com.sakshigautam.ledger.posting.PostingService;
import com.sakshigautam.ledger.posting.TransactionType;
import com.sakshigautam.ledger.security.CurrentClient;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Transfers between customer accounts, and deposits from External funding. */
@Service
public class TransferService {

    private final AccountLocks locks;
    private final AccountService accounts;
    private final PostingService posting;
    private final LedgerProperties limits;

    TransferService(AccountLocks locks, AccountService accounts, PostingService posting, LedgerProperties limits) {
        this.locks = locks;
        this.accounts = accounts;
        this.posting = posting;
        this.limits = limits;
    }

    /** Only the owner of the sending account may move its money, not even an admin. */
    @Transactional
    public PostedTransaction transfer(CurrentClient client, UUID fromId, UUID toId, long amountPaise,
            String reference) {
        requirePositive(amountPaise);
        if (amountPaise > limits.maxTransferPaise()) {
            throw invalid("One transfer can move at most " + limits.maxTransferPaise() + " paise");
        }
        if (fromId.equals(toId)) {
            throw invalid("An account can't transfer to itself");
        }
        Map<UUID, Account> locked = locks.lockCustomers(Set.of(fromId, toId));
        if (!locked.get(fromId).isOwnedBy(client)) {
            throw new LedgerException(ErrorCode.FORBIDDEN, "Account " + fromId + " belongs to another client");
        }
        return posting.move(TransactionType.TRANSFER, EventType.TransferPosted,
                locked.get(fromId), locked.get(toId), amountPaise, reference, fromId);
    }

    @Transactional
    public PostedTransaction deposit(UUID accountId, long amountPaise, String reference) {
        requirePositive(amountPaise);
        if (accountId.equals(Account.EXTERNAL_FUNDING)) {
            throw invalid("External funding can't receive a deposit");
        }
        Map<UUID, Account> locked = locks.lock(Set.of(Account.EXTERNAL_FUNDING, accountId));
        return posting.move(TransactionType.DEPOSIT, EventType.DepositPosted,
                locked.get(Account.EXTERNAL_FUNDING), locked.get(accountId), amountPaise, reference, accountId);
    }

    /** Visible to the owners of both accounts, and to admins. */
    @Transactional(readOnly = true)
    public PostedTransaction getTransfer(CurrentClient client, UUID id) {
        PostedTransaction transfer = findTransfer(id);
        List<UUID> accountIds = transfer.lines().stream().map(PostedTransaction.Line::accountId).toList();
        if (!client.isAdmin() && !accounts.ownsAny(client, accountIds)) {
            throw new LedgerException(ErrorCode.FORBIDDEN, "Transfer " + id + " belongs to other clients");
        }
        return transfer;
    }

    @Transactional(readOnly = true)
    public boolean isReversed(UUID transferId) {
        return posting.isReversed(transferId);
    }

    /**
     * Sends a transfer's money back. Refused if the receiver no longer has it available, or if either
     * account is frozen or closed. The access rules let only admins get here.
     */
    @Transactional
    public PostedTransaction reverse(UUID transferId, String reference) {
        PostedTransaction transfer = findTransfer(transferId);
        UUID senderId = transfer.lines().getFirst().accountId();
        UUID receiverId = transfer.lines().getLast().accountId();
        Map<UUID, Account> locked = locks.lockCustomers(Set.of(senderId, receiverId));
        return posting.reverse(transfer, locked.get(receiverId), locked.get(senderId), reference);
    }

    private PostedTransaction findTransfer(UUID id) {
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
