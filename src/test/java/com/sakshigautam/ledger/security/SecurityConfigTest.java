package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The security rules alone: no database, no Docker. */
@WebMvcTest(SecurityConfigTest.NoController.class)
@ActiveProfiles("test")
@Import({SecurityConfig.class, RateLimiter.class})
class SecurityConfigTest {

    /** Keeps the real controllers, and the services they need, out of this test. */
    static class NoController {
    }

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    ApiKeys keys;

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/accounts", "/anything-else", "/actuator", "/actuator/env", "/actuator/prometheus"})
    void refusesRequestsWithoutCredentials(String path) {
        assertThat(mvc.get().uri(path)).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void refusesWritesTheSameWay() {
        // 401 and not 403: CSRF protection must not answer first.
        assertThat(mvc.post().uri("/api/v1/transfers")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void letsHealthThroughWithoutCredentials() {
        // The endpoint isn't loaded in this small test, so passing security shows up as "not found".
        assertThat(mvc.get().uri("/actuator/health")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @CsvSource({
        "POST, /api/v1/deposits", "POST, /api/v1/accounts/1/freeze", "POST, /api/v1/accounts/1/unfreeze",
        "POST, /api/v1/accounts/1/close", "POST, /api/v1/transfers/1/reverse", "GET, /api/v1/admin/reconciliation/latest", "GET, /actuator/prometheus"
    })
    void adminEndpointsNeedAnAdminKey(String method, String path) {
        assertThat(as(ClientRole.CLIENT, method, path)).hasStatus(HttpStatus.FORBIDDEN).bodyText().contains("FORBIDDEN");
        // No endpoint is loaded here, so getting past security shows up as "not found".
        assertThat(as(ClientRole.ADMIN, method, path)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void anyKnownKeyOpensTheOrdinaryEndpoints() {
        assertThat(as(ClientRole.CLIENT, "POST", "/api/v1/transfers")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().uri("/api/v1/transfers").header("X-API-Key", "unknown"))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    private MvcTestResult as(ClientRole role, String method, String path) {
        when(keys.findOwner("key")).thenReturn(
                Optional.of(new ApiKeys.KeyOwner(new CurrentClient(UUID.randomUUID(), role), 100)));
        return mvc.method(HttpMethod.valueOf(method)).uri(path).header("X-API-Key", "key").exchange();
    }

    @Test
    void createsNoSession() {
        assertThat(mvc.get().uri("/api/v1/accounts")).doesNotContainHeader("Set-Cookie");
    }
}
