package com.sakshigautam.ledger.transfer;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.idempotency.Idempotency;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/** Counts and times transfer requests. Repeats answered from storage are left out: they move nothing. */
@Component
class TransferMetrics {

    private enum Result {
        /** The money moved. */
        POSTED,
        /** Not allowed, such as too little money. */
        REFUSED,
        /** Given up after the last retry; the client can send it again. */
        CONFLICT,
        /** A bug or an outage on our side. */
        ERROR
    }

    private final Map<Result, Counter> transfers = new EnumMap<>(Result.class);
    private final Timer latency;

    TransferMetrics(MeterRegistry metrics) {
        // All registered now, so that each one starts at 0 instead of appearing with its first transfer.
        for (Result result : Result.values()) {
            transfers.put(result, Counter.builder("ledger.transfers").description("Transfer requests, by result")
                    .tag("result", result.name().toLowerCase(Locale.ROOT)).register(metrics));
        }
        latency = Timer.builder("ledger.transfer.latency").description("Time to handle a transfer, retries included")
                .publishPercentileHistogram().minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofSeconds(10)).register(metrics);
    }

    ResponseEntity<String> record(Supplier<ResponseEntity<String>> transfer) {
        long start = System.nanoTime();
        try {
            ResponseEntity<String> response = transfer.get();
            if (!Idempotency.isReplay(response)) {
                count(response.getStatusCode().is2xxSuccessful() ? Result.POSTED : Result.REFUSED, start);
            }
            return response;
        } catch (LedgerException refusal) {
            count(refusal.code() == ErrorCode.CONCURRENT_UPDATE ? Result.CONFLICT : Result.REFUSED, start);
            throw refusal;
        } catch (RuntimeException failure) {
            count(Result.ERROR, start);
            throw failure;
        }
    }

    private void count(Result result, long start) {
        transfers.get(result).increment();
        latency.record(Duration.ofNanos(System.nanoTime() - start));
    }
}
