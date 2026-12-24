package com.sakshigautam.ledger.idempotency;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The table of used keys and their responses. */
@Component
class IdempotencyKeys {

    static final Duration LIFETIME = Duration.ofHours(24);

    private record Row(String requestHash, StoredResponse response) {
    }

    private final JdbcClient jdbc;

    IdempotencyKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims a key for this transaction, or returns the response already stored for it. If another
     * transaction holds the same key, PostgreSQL makes this one wait: when the other commits, its
     * response is returned here; when it rolls back, the key is free again and this one gets it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StoredResponse> claim(UUID clientId, String key, String requestHash) {
        int claimed = jdbc.sql("""
                insert into idempotency_keys (client_id, key, request_hash, expires_at)
                values (:client, :key, :hash, now() + make_interval(secs => :lifetime))
                on conflict (client_id, key) do update
                set request_hash = excluded.request_hash, expires_at = excluded.expires_at,
                    response_status = null, response_body = null
                where idempotency_keys.expires_at <= now()""")
                .param("client", clientId).param("key", key).param("hash", requestHash)
                .param("lifetime", LIFETIME.toSeconds())
                .update();
        if (claimed == 1) {
            return Optional.empty();
        }
        Row row = jdbc.sql("""
                select request_hash, response_status, response_body from idempotency_keys
                where client_id = ? and key = ?""")
                .params(clientId, key)
                .query((columns, number) -> new Row(columns.getString("request_hash"),
                        new StoredResponse(columns.getInt("response_status"), columns.getString("response_body"))))
                .single();
        if (!row.requestHash().equals(requestHash)) {
            throw new LedgerException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "This Idempotency-Key was already used for a different request");
        }
        return Optional.of(row.response());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void store(UUID clientId, String key, StoredResponse response) {
        jdbc.sql("update idempotency_keys set response_status = ?, response_body = ? where client_id = ? and key = ?")
                .params(response.status(), response.body(), clientId, key)
                .update();
    }

    /** Expired keys already count as unused; this only stops the table from growing forever. */
    @Scheduled(fixedRate = 1, timeUnit = TimeUnit.HOURS)
    @Transactional
    public int deleteExpired() {
        return jdbc.sql("delete from idempotency_keys where expires_at <= now()").update();
    }
}
