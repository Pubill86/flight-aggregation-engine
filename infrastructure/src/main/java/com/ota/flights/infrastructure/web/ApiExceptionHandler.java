package com.ota.flights.infrastructure.web;

import com.ota.flights.application.cursor.InvalidCursorException;
import com.ota.flights.application.port.in.InvalidRequestException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Maps every error to RFC 9457 problem details (ADR-0008). Each body has {@code type}, {@code title},
 * {@code status} and {@code detail}; {@code invalid-request} adds {@code errors} (field to message). Spring MVC's own
 * errors (405, 406, 415) keep their status and use the same format. A 500 never reveals the exception.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String TYPE_PREFIX = "/problems/";
    private static final Logger LOG = Logger.getLogger(ApiExceptionHandler.class.getName());

    @ExceptionHandler(InvalidRequestException.class)
    ProblemDetail invalidRequest(InvalidRequestException e) {
        return invalidRequest(e.fieldErrors());
    }

    @ExceptionHandler(InvalidCursorException.class)
    ProblemDetail invalidCursor(InvalidCursorException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid-cursor", "Invalid cursor",
                e.getMessage() + ". Restart the search without a cursor.");
    }

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "not-found", "Not found", e.getMessage());
    }

    @ExceptionHandler(UnavailableException.class)
    ResponseEntity<ProblemDetail> unavailable(UnavailableException e) {
        LOG.log(Level.WARNING, e.getMessage(), e.getCause());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5")
                .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "unavailable", "Service unavailable", e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        LOG.log(Level.SEVERE, "unhandled error", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Internal error",
                "The request could not be processed.");
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
                                                        HttpStatusCode status, WebRequest request) {
        String field = ex instanceof MethodArgumentTypeMismatchException m ? m.getName() : ex.getPropertyName();
        return ResponseEntity.badRequest()
                .body(invalidRequest(Map.of(field == null ? "request" : field, expectation(ex.getRequiredType()))));
    }

    private static final java.util.Set<Class<?>> INTEGRAL = java.util.Set.of(Integer.class, int.class, Long.class,
            long.class, Short.class, short.class, Byte.class, byte.class, java.math.BigInteger.class);

    /** Describes the expected value in client terms; Java type names are not part of the API. */
    static String expectation(Class<?> type) {
        if (type == null) {
            return "has an invalid value";
        }
        if (type == java.time.LocalDate.class) {
            return "must be a date in YYYY-MM-DD format";
        }
        if (type == java.util.UUID.class) {
            return "must be a UUID";
        }
        if (INTEGRAL.contains(type)) {
            return "must be a whole number";
        }
        if (Number.class.isAssignableFrom(type)) {
            return "must be a number";
        }
        if (type.isEnum()) {
            // name(), not toString(): the converter accepts constant names
            return "must be one of " + java.util.Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name())
                    .collect(java.util.stream.Collectors.joining(", "));
        }
        return "has an invalid value";
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        return ResponseEntity.badRequest().body(invalidRequest(Map.of("body", "missing or malformed JSON")));
    }

    static ProblemDetail invalidRequest(Map<String, String> errors) {
        ProblemDetail p = problem(HttpStatus.BAD_REQUEST, "invalid-request", "Invalid request",
                "One or more parameters are invalid.");
        p.setProperty("errors", new TreeMap<>(errors));
        return p;
    }

    static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setType(URI.create(TYPE_PREFIX + type));
        p.setTitle(title);
        return p;
    }

    /** An unknown offer, job or dead letter (404). */
    public static final class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    /** A dependency needed by the request failed or is disabled (503). */
    public static final class UnavailableException extends RuntimeException {
        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
