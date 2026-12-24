package com.sakshigautam.ledger.idempotency;

import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.ErrorHandler;
import com.sakshigautam.ledger.common.LedgerException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Makes a request that moves money safe to repeat. The key, the money movement and the response are
 * saved in one database transaction, so after a crash either all of them exist or none do.
 */
@Service
public class Idempotency {

    public static final String HEADER = "Idempotency-Key";
    private static final int MAX_KEY_LENGTH = 255;

    private final IdempotencyKeys keys;
    private final TransactionTemplate inTransaction;
    private final ConflictRetry retry;
    private final JsonMapper json;
    private final Counter replays;

    Idempotency(IdempotencyKeys keys, TransactionTemplate inTransaction, ConflictRetry retry, JsonMapper json,
            MeterRegistry metrics) {
        this.keys = keys;
        this.inTransaction = inTransaction;
        this.retry = retry;
        this.json = json;
        this.replays = Counter.builder("ledger.idempotent.replays")
                .description("Repeated requests answered from storage").register(metrics);
    }

    /**
     * Runs the action once per client and key, and answers every repeat with the first response.
     *
     * @param endpoint names the action, so one key can't be used for two different ones
     * @param request  the parsed request; formatting differences don't make it a different request
     * @param action   returns the response body; refuses by throwing {@link LedgerException}
     */
    public ResponseEntity<String> run(UUID clientId, String key, String endpoint, Object request,
            Supplier<?> action) {
        return run(clientId, key, endpoint, request, HttpStatus.CREATED, action);
    }

    /** Like the other run, for actions whose success status isn't 201. */
    public ResponseEntity<String> run(UUID clientId, String key, String endpoint, Object request,
            HttpStatus success, Supplier<?> action) {
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new LedgerException(ErrorCode.VALIDATION_FAILED,
                    HEADER + " must have 1 to " + MAX_KEY_LENGTH + " characters");
        }
        String requestHash = hash(endpoint, request);
        try {
            return runOnce(clientId, key, requestHash, () -> new StoredResponse(success.value(),
                    json.writeValueAsString(action.get())));
        } catch (LedgerException refusal) {
            // Neither is a final answer to this request, so the key stays usable.
            if (refusal.code() == ErrorCode.IDEMPOTENCY_KEY_REUSED || refusal.code() == ErrorCode.CONCURRENT_UPDATE) {
                throw refusal;
            }
            // The refusal undid its transaction, key included, so it is stored in a new one. If a copy
            // of this request finished in between, its response wins: all copies get the same answer.
            return runOnce(clientId, key, requestHash, () -> new StoredResponse(refusal.code().status().value(),
                    json.writeValueAsString(ErrorHandler.problem(refusal.code(), refusal.getMessage()))));
        }
    }

    private ResponseEntity<String> runOnce(UUID clientId, String key, String requestHash,
            Supplier<StoredResponse> action) {
        ResponseEntity<String> response = retry.run(() -> inTransaction.execute(status -> {
            Optional<StoredResponse> stored = keys.claim(clientId, key, requestHash);
            if (stored.isPresent()) {
                return stored.get().toResponse(true);
            }
            StoredResponse first = action.get();
            keys.store(clientId, key, first);
            return first.toResponse(false);
        }));
        if (isReplay(response)) {
            replays.increment();
        }
        return response;
    }

    /** Whether this response repeats an earlier one, so that nothing was done this time. */
    public static boolean isReplay(ResponseEntity<?> response) {
        return response.getHeaders().containsHeader(StoredResponse.REPLAYED);
    }

    String hash(String endpoint, Object request) {
        String content = endpoint + "\n" + json.writeValueAsString(request);
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java has SHA-256", exception);
        }
    }
}
