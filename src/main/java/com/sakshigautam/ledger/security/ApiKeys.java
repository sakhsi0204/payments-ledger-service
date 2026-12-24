package com.sakshigautam.ledger.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Finds clients by API key. Only a key's SHA-256 hash is stored, so a leaked database reveals no
 * keys. A fast hash is safe here because keys are long and random, unlike passwords.
 */
@Component
public class ApiKeys {

    static final int MIN_LENGTH = 32;

    private final JdbcClient jdbc;

    ApiKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<CurrentClient> findClient(String key) {
        return jdbc.sql("select id, role from api_clients where key_hash = ?").param(hash(key))
                .query((row, number) -> new CurrentClient(row.getObject("id", UUID.class),
                        ClientRole.valueOf(row.getString("role"))))
                .optional();
    }

    /** Creates the client, or replaces its key; the old key stops working at once. */
    public void save(CurrentClient client, String name, String key) {
        if (key.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("The API key for \"" + name + "\" must have at least " + MIN_LENGTH
                    + " characters. Create one with: openssl rand -hex 32");
        }
        jdbc.sql("""
                insert into api_clients (id, name, key_hash, role) values (?, ?, ?, ?)
                on conflict (id) do update
                set name = excluded.name, key_hash = excluded.key_hash, role = excluded.role""")
                .params(client.id(), name, hash(key), client.role().name())
                .update();
    }

    static String hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java has SHA-256", exception);
        }
    }
}
