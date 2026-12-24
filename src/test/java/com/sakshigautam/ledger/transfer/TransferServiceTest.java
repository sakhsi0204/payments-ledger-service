package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sakshigautam.ledger.account.Account;
import com.sakshigautam.ledger.account.AccountLocks;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.outbox.EventType;
import com.sakshigautam.ledger.posting.PostingService;
import com.sakshigautam.ledger.posting.TransactionType;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Request rules that are checked before any account is locked. */
class TransferServiceTest {

    private static final long MAX = 1_000;
    private static final UUID FROM = UUID.randomUUID();
    private static final UUID TO = UUID.randomUUID();

    private final AccountLocks locks = mock();
    private final PostingService posting = mock();
    private final TransferService service = new TransferService(locks, posting, new LedgerProperties(MAX));

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void amountMustBePositive(long amount) {
        invalid(() -> service.transfer(FROM, TO, amount, null));
        invalid(() -> service.deposit(TO, amount, null));
    }

    @Test
    void cannotTransferToTheSameAccount() {
        invalid(() -> service.transfer(FROM, FROM, 1, null));
    }

    @Test
    void externalFundingCannotReceiveADeposit() {
        invalid(() -> service.deposit(Account.EXTERNAL_FUNDING, 1, null));
    }

    @Test
    void transferIsAllowedUpToTheLimit() {
        invalid(() -> service.transfer(FROM, TO, MAX + 1, null));

        Account from = Account.customer(UUID.randomUUID(), "From");
        Account to = Account.customer(UUID.randomUUID(), "To");
        when(locks.lockCustomers(any())).thenReturn(Map.of(FROM, from, TO, to));
        service.transfer(FROM, TO, MAX, "rent");
        verify(posting).move(TransactionType.TRANSFER, EventType.TransferPosted, from, to, MAX, "rent", FROM);
    }

    private void invalid(ThrowingCallable action) {
        assertThatExceptionOfType(LedgerException.class).isThrownBy(action)
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        verifyNoInteractions(locks, posting);
    }
}
