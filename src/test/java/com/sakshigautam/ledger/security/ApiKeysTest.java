package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.common.LockingStrategy;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class ApiKeysTest {

    private static final String KEY_A = "a".repeat(32);
    private static final String KEY_B = "b".repeat(32);

    private final ApiKeys keys = mock();

    @Test
    void hashesWithSha256() {
        // The standard test value for SHA-256 of "abc".
        assertThat(ApiKeys.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void refusesAShortKeyWithoutRepeatingIt() {
        JdbcClient jdbc = mock();
        assertThatThrownBy(() -> new ApiKeys(jdbc, new LedgerProperties(1, 1, LockingStrategy.ROW, 1)).save(StartupKeys.ADMIN, "Admin", "change-me"))
                .hasMessageContaining("at least 32").hasMessageContaining("openssl")
                .message().doesNotContain("change-me");
        verifyNoInteractions(jdbc);
    }

    @Test
    void startupSavesOnlyTheKeysThatAreSet() {
        new StartupKeys(keys, KEY_A, " ").run(null);
        verify(keys).save(StartupKeys.ADMIN, "Admin", KEY_A);
        verifyNoMoreInteractions(keys);
    }

    @Test
    void startupRefusesOneKeyForBothRoles() {
        assertThatThrownBy(() -> new StartupKeys(keys, KEY_A, KEY_A).run(null)).hasMessageContaining("different");
        verifyNoInteractions(keys);
        new StartupKeys(keys, KEY_A, KEY_B).run(null);
        verify(keys).save(StartupKeys.DEMO, "Demo client", KEY_B);
    }
}
