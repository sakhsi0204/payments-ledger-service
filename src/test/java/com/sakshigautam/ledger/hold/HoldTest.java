package com.sakshigautam.ledger.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class HoldTest {

    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    private static final Duration WEEK = Duration.ofDays(7);

    private final Hold hold = new Hold(UUID.randomUUID(), UUID.randomUUID(), 100, NOW, WEEK);

    @ParameterizedTest
    @ValueSource(longs = {1, 60, 100})
    void canCaptureAnyPartOfTheHold(long paise) {
        hold.capture(paise, NOW);
        assertThat(hold.getStatus()).isEqualTo(HoldStatus.CAPTURED);
        assertThat(hold.getCapturedPaise()).isEqualTo(paise);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 101})
    void cannotCaptureMoreThanTheHoldOrNothing(long paise) {
        refused(ErrorCode.VALIDATION_FAILED, () -> hold.capture(paise, NOW));
        assertThat(hold.isActive()).isTrue();
    }

    @Test
    void canBeCapturedUntilTheMomentItExpires() {
        refused(ErrorCode.HOLD_NOT_ACTIVE, () -> hold.capture(1, NOW.plus(WEEK)));
        hold.capture(1, NOW.plus(WEEK).minusMillis(1));
    }

    @ParameterizedTest
    @EnumSource(names = {"CAPTURED", "RELEASED", "EXPIRED"})
    void endsOnlyOnce(HoldStatus ending) {
        switch (ending) {
            case CAPTURED -> hold.capture(1, NOW);
            case RELEASED -> hold.release();
            default -> hold.expire();
        }
        refused(ErrorCode.HOLD_NOT_ACTIVE, () -> hold.capture(1, NOW));
        refused(ErrorCode.HOLD_NOT_ACTIVE, hold::release);
        refused(ErrorCode.HOLD_NOT_ACTIVE, hold::expire);
        assertThat(hold.getStatus()).isEqualTo(ending);
    }

    private static void refused(ErrorCode code, ThrowingCallable action) {
        assertThatExceptionOfType(LedgerException.class).isThrownBy(action)
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(code));
    }
}
