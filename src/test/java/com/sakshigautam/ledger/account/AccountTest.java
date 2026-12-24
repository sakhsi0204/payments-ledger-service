package com.sakshigautam.ledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AccountTest {

    private final Account account = Account.customer(UUID.randomUUID(), "Savings");

    @Test
    void startsActiveAndEmpty() {
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getBalancePaise()).isZero();
        assertThat(account.availablePaise()).isZero();
    }

    @Test
    void canSpendEverythingButNotMore() {
        account.apply(100);
        account.apply(-100);
        assertThat(account.getBalancePaise()).isZero();
        refused(ErrorCode.INSUFFICIENT_FUNDS, () -> account.apply(-1));
        assertThat(account.getBalancePaise()).isZero();
    }

    @Test
    void cannotSpendMoneyReservedByAHold() {
        account.apply(100);
        ReflectionTestUtils.setField(account, "heldPaise", 60L);
        assertThat(account.availablePaise()).isEqualTo(40);
        refused(ErrorCode.INSUFFICIENT_FUNDS, () -> account.apply(-41));
        account.apply(-40);
        assertThat(account.getBalancePaise()).isEqualTo(60);
    }

    @Test
    void reservingMoneyLowersOnlyWhatIsAvailable() {
        account.apply(100);
        account.reserve(70);
        assertThat(account.getBalancePaise()).isEqualTo(100);
        assertThat(account.availablePaise()).isEqualTo(30);
        refused(ErrorCode.INSUFFICIENT_FUNDS, () -> account.reserve(31));

        account.freeze();
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> account.reserve(1));
        account.unreserve(70);
        assertThat(account.availablePaise()).isEqualTo(100);
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> account.unreserve(1));
    }

    @Test
    void systemAccountMayGoNegative() {
        Account external = Account.system("External funding");
        external.apply(-500);
        assertThat(external.getBalancePaise()).isEqualTo(-500);
    }

    @Test
    void frozenAccountCannotSendOrReceiveUntilUnfrozen() {
        account.apply(100);
        account.freeze();
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> account.apply(1));
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> account.apply(-1));
        account.unfreeze();
        account.apply(-1);
        assertThat(account.getBalancePaise()).isEqualTo(99);
    }

    @Test
    void closesOnlyWhenEmpty() {
        account.apply(1);
        refused(ErrorCode.BALANCE_NOT_ZERO, account::close);
        account.apply(-1);
        account.close();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.CLOSED);
    }

    @Test
    void closedIsFinal() {
        account.close();
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, account::freeze);
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, account::unfreeze);
        refused(ErrorCode.ACCOUNT_NOT_ACTIVE, () -> account.apply(1));
    }

    @Test
    void aBalanceTooLargeToStoreIsAnErrorNotAWrapAround() {
        account.apply(Long.MAX_VALUE);
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> account.apply(1));
    }

    private static void refused(ErrorCode code, ThrowingCallable action) {
        assertThatExceptionOfType(LedgerException.class).isThrownBy(action)
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(code));
    }
}
