package com.sakshigautam.ledger.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class ErrorHandlerTest {

    @RestController
    static class Failing {

        @GetMapping("/bug")
        void bug() {
            throw new IllegalStateException("password=hunter2");
        }

        @GetMapping("/refused")
        void refused() {
            throw new LedgerException(ErrorCode.INSUFFICIENT_FUNDS, "Not enough");
        }
    }

    private final MockMvcTester mvc = MockMvcTester.create(MockMvcBuilders.standaloneSetup(new Failing())
            .setControllerAdvice(new ErrorHandler()).build());

    @Test
    void unexpectedErrorsHideTheirDetails() {
        MvcTestResult result = mvc.get().uri("/bug").exchange();
        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyText().contains("INTERNAL_ERROR").doesNotContain("hunter2", "IllegalState");
    }

    @Test
    void refusalsKeepTheirCodeAndReason() {
        MvcTestResult result = mvc.get().uri("/refused").exchange();
        assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyText().contains("INSUFFICIENT_FUNDS", "Not enough");
    }

    @Test
    void springsOwnErrorsGetACodeToo() {
        assertThat(mvc.post().uri("/bug")).hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyText().contains("METHOD_NOT_ALLOWED");
    }
}
