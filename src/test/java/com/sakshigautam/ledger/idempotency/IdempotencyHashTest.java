package com.sakshigautam.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.util.UUID;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class IdempotencyHashTest {

    private record Payment(String to, long amountPaise) {
    }

    private final IdempotencyKeys keys = mock();
    private final Idempotency idempotency =
            new Idempotency(keys, mock(TransactionTemplate.class), mock(ConflictRetry.class), JsonMapper.builder().build(), new SimpleMeterRegistry());

    @Test
    void theSameRequestHasTheSameHash() {
        assertThat(idempotency.hash("POST /a", new Payment("x", 1)))
                .isEqualTo(idempotency.hash("POST /a", new Payment("x", 1)));
    }

    @Test
    void anyDifferenceChangesTheHash() {
        String original = idempotency.hash("POST /a", new Payment("x", 1));
        assertThat(original)
                .isNotEqualTo(idempotency.hash("POST /b", new Payment("x", 1)))
                .isNotEqualTo(idempotency.hash("POST /a", new Payment("y", 1)))
                .isNotEqualTo(idempotency.hash("POST /a", new Payment("x", 2)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void refusesABlankKey(String key) {
        refused(key);
    }

    @Test
    void refusesAKeyThatIsTooLong() {
        refused("k".repeat(256));
    }

    private void refused(String key) {
        assertThatExceptionOfType(LedgerException.class)
                .isThrownBy(() -> idempotency.run(UUID.randomUUID(), key, "POST /a", "body", () -> "never"))
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        verifyNoInteractions(keys);
    }
}
