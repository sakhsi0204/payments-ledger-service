package com.sakshigautam.ledger.common;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * Gives every error the same shape: problem-details JSON (RFC 9457) with a stable code, and for
 * invalid input a list of the fields at fault.
 */
@RestControllerAdvice
public class ErrorHandler extends ResponseEntityExceptionHandler {

    /** One field that was refused, and why. */
    public record FieldProblem(String field, String message) {
    }

    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler
    ProblemDetail refused(LedgerException exception) {
        return problem(exception.code(), exception.getMessage());
    }

    /** Anything unexpected is our fault: log the details, but don't show them to the client. */
    @ExceptionHandler
    ProblemDetail unexpected(Exception exception) {
        log.error("Unexpected error", exception);
        return problem(ErrorCode.INTERNAL_ERROR, "Something went wrong on our side");
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return invalid("Some fields are not valid", exception.getFieldErrors().stream()
                .map(error -> new FieldProblem(error.getField(), error.getDefaultMessage()))
                .toList());
    }

    /** Invalid query parameters. */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException exception, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        return invalid("Some parameters are not valid", exception.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error -> new FieldProblem(
                        result.getMethodParameter().getParameterName(), error.getDefaultMessage())))
                .toList());
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // Too large: noticed while the JSON was being read, so it arrives wrapped in a JSON error.
        if (exception.getMostSpecificCause() instanceof LedgerException refusal) {
            return ResponseEntity.of(refused(refusal)).build();
        }
        // DatabindException: valid JSON that doesn't fit the request. InputCoercionException: a number too big to store.
        if (exception.getCause() instanceof JacksonException cause && !cause.getPath().isEmpty()
                && (cause instanceof DatabindException || cause instanceof InputCoercionException)) {
            String field = cause.getPath().getLast().getPropertyName();
            String message = cause instanceof UnrecognizedPropertyException
                    ? "is not a known field" : "has the wrong type or format";
            return invalid("Some fields are not valid", List.of(new FieldProblem(field, message)));
        }
        return invalid("The request body is missing or is not valid JSON", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleServletRequestBindingException(ServletRequestBindingException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (exception instanceof MissingRequestHeaderException missing) {
            return invalid("A required header is missing",
                    List.of(new FieldProblem(missing.getHeaderName(), "is required")));
        }
        return super.handleServletRequestBindingException(exception, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String field = exception instanceof MethodArgumentTypeMismatchException mismatch
                ? mismatch.getName() : exception.getPropertyName();
        return invalid("Some fields are not valid",
                List.of(new FieldProblem(field, "has the wrong type or format")));
    }

    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return ResponseEntity.of(problem(ErrorCode.NOT_FOUND, "There is nothing at this address")).build();
    }

    /** Every other error Spring raises itself, such as a wrong method or content type. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(exception, body, headers, status, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            problem.setProperty("code", codeFor(status));
        }
        return response;
    }

    private static ErrorCode codeFor(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> status.is4xxClientError() ? ErrorCode.VALIDATION_FAILED : ErrorCode.INTERNAL_ERROR;
        };
    }

    private static ResponseEntity<Object> invalid(String detail, List<FieldProblem> errors) {
        ProblemDetail problem = problem(ErrorCode.VALIDATION_FAILED, detail);
        if (!errors.isEmpty()) {
            problem.setProperty("errors", errors);
        }
        return ResponseEntity.of(problem).build();
    }

    public static ProblemDetail problem(ErrorCode code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(code.status(), detail);
        problem.setProperty("code", code);
        return problem;
    }
}
