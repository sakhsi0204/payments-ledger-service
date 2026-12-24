package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The security rules alone: no database, no Docker. */
@WebMvcTest(SecurityConfigTest.NoController.class)
@ActiveProfiles("test")
@Import(SecurityConfig.class)
class SecurityConfigTest {

    /** Keeps the real controllers, and the services they need, out of this test. */
    static class NoController {
    }

    @Autowired
    MockMvcTester mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/", "/api/v1/accounts", "/actuator", "/actuator/env", "/actuator/prometheus"})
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

    @Test
    void createsNoSession() {
        assertThat(mvc.get().uri("/api/v1/accounts")).doesNotContainHeader("Set-Cookie");
    }
}
