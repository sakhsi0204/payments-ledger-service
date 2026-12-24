package com.sakshigautam.ledger.common;

import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns refusals into problem-details JSON (RFC 9457) with a stable code. */
@RestControllerAdvice
class ErrorHandler {

    @ExceptionHandler
    ProblemDetail refused(LedgerException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(exception.code().status(), exception.getMessage());
        problem.setProperty("code", exception.code());
        return problem;
    }
}
