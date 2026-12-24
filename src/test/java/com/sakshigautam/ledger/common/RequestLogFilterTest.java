package com.sakshigautam.ledger.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestLogFilterTest {

    private final RequestLogFilter filter = new RequestLogFilter();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/accounts/1");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private String idDuringRequest;

    @Test
    void keepsTheCallersId() throws Exception {
        assertThat(idFor("order-42_a.b")).isEqualTo("order-42_a.b");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "two words", "line\nbreak", "{\"level\":\"ERROR\"}", "नमस्ते"})
    void replacesAnUnsafeId(String sent) throws Exception {
        assertThat(UUID.fromString(idFor(sent))).isNotNull();
    }

    @Test
    void replacesAnIdThatIsTooLong() throws Exception {
        assertThat(idFor("x".repeat(64))).hasSize(64);
        assertThat(UUID.fromString(idFor("x".repeat(65)))).isNotNull();
    }

    @Test
    void theNextRequestOnTheSameThreadStartsClean() {
        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            MDC.put(RequestLogFilter.CLIENT_ID, "someone");
            throw new ServletException("broken");
        })).hasMessage("broken");
        assertThat(MDC.get(RequestLogFilter.REQUEST_ID)).isNull();
        assertThat(MDC.get(RequestLogFilter.CLIENT_ID)).isNull();
    }

    private String idFor(String sent) throws Exception {
        MockHttpServletRequest withId = new MockHttpServletRequest("GET", "/api/v1/accounts/1");
        withId.addHeader("X-Request-Id", sent);
        MockHttpServletResponse answer = new MockHttpServletResponse();
        filter.doFilter(withId, answer, (req, res) -> idDuringRequest = MDC.get(RequestLogFilter.REQUEST_ID));
        assertThat(answer.getHeader("X-Request-Id")).isEqualTo(idDuringRequest);
        return idDuringRequest;
    }
}
