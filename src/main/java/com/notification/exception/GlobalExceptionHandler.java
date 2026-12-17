package com.notification.exception;

import com.notification.config.CorrelationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final Clock clock;

    public GlobalExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyConflict(
            IdempotencyConflictException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.CONFLICT,
                "IDEMPOTENCY_CONFLICT",
                "Idempotency conflict",
                exception.getMessage(),
                request,
                null);
    }

    @ExceptionHandler(InvalidIdempotencyKeyException.class)
    public ResponseEntity<ProblemDetail> handleInvalidIdempotencyKey(
            InvalidIdempotencyKeyException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "INVALID_IDEMPOTENCY_KEY",
                "Invalid idempotency key",
                exception.getMessage(),
                request,
                null);
    }

    @ExceptionHandler(NotificationNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotificationNotFound(
            NotificationNotFoundException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.NOT_FOUND,
                "NOTIFICATION_NOT_FOUND",
                "Notification not found",
                "The requested notification does not exist.",
                request,
                null);
    }

    @ExceptionHandler(NotificationInsertException.class)
    public ResponseEntity<ProblemDetail> handleNotificationInsert(
            NotificationInsertException exception, HttpServletRequest request) {
        log.error("Notification persistence failed; correlationId={}", correlationId(request), exception);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "NOTIFICATION_PERSISTENCE_FAILED",
                "Notification persistence failed",
                "The notification could not be persisted.",
                request,
                null);
    }


    @ExceptionHandler(TenantAccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleTenantAccessDenied(
            TenantAccessDeniedException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.FORBIDDEN,
                "TENANT_ACCESS_DENIED",
                "Tenant access denied",
                "The authenticated tenant is unknown, inactive or missing a valid tenant identity.",
                request,
                null);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ProblemDetail> handleRateLimitExceeded(
            RateLimitExceededException exception, HttpServletRequest request) {
        return problemWithRetryAfter(
                "RATE_LIMIT_EXCEEDED",
                "Tenant rate limit exceeded",
                "The tenant request rate limit has been reached.",
                exception.getRetryAfterSeconds(),
                request);
    }

    @ExceptionHandler(DailyQuotaExceededException.class)
    public ResponseEntity<ProblemDetail> handleDailyQuotaExceeded(
            DailyQuotaExceededException exception, HttpServletRequest request) {
        return problemWithRetryAfter(
                "DAILY_QUOTA_EXCEEDED",
                "Daily notification quota exceeded",
                "The tenant daily notification quota has been reached.",
                exception.getRetryAfterSeconds(),
                request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(
            MethodArgumentNotValidException exception, HttpServletRequest request) {
        Map<String, List<String>> errors = new TreeMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error ->
                errors.computeIfAbsent(error.getField(), ignored -> new ArrayList<>())
                        .add(error.getDefaultMessage()));
        errors.replaceAll((field, messages) -> messages.stream().distinct().sorted().toList());
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                "Request validation failed",
                "One or more request fields are invalid.",
                request,
                errors);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException exception, HttpServletRequest request) {
        Map<String, List<String>> errors = new TreeMap<>();
        for (ConstraintViolation<?> violation : exception.getConstraintViolations()) {
            String path = violation.getPropertyPath().toString();
            String field = path.substring(path.lastIndexOf('.') + 1);
            errors.computeIfAbsent(field, ignored -> new ArrayList<>()).add(violation.getMessage());
        }
        errors.replaceAll((field, messages) -> messages.stream().distinct().sorted().toList());
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                "Request validation failed",
                "One or more request parameters are outside the allowed range.",
                request,
                errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception, HttpServletRequest request) {
        Map<String, List<String>> errors = Map.of(
                exception.getName(), List.of("Must be a valid value for this parameter."));
        return problem(
                HttpStatus.BAD_REQUEST,
                "INVALID_PARAMETER",
                "Invalid request parameter",
                "A request parameter has an invalid value.",
                request,
                errors);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> handleMissingParameter(
            MissingServletRequestParameterException exception, HttpServletRequest request) {
        Map<String, List<String>> errors = Map.of(
                exception.getParameterName(), List.of("This parameter is required."));
        return problem(
                HttpStatus.BAD_REQUEST,
                "MISSING_PARAMETER",
                "Missing request parameter",
                "A required request parameter is missing.",
                request,
                errors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableMessage(
            HttpMessageNotReadableException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST_BODY",
                "Invalid request body",
                "The request body is malformed or contains an unsupported value.",
                request,
                null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.METHOD_NOT_ALLOWED,
                "METHOD_NOT_ALLOWED",
                "Method not allowed",
                "The HTTP method is not supported for this resource.",
                request,
                null);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(
            IllegalArgumentException exception, HttpServletRequest request) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST",
                "Invalid request",
                "One or more request values are invalid.",
                request,
                null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(
            Exception exception, HttpServletRequest request) {
        log.error("Unhandled request failure; correlationId={}", correlationId(request), exception);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "Internal server error",
                "An unexpected error occurred.",
                request,
                null);
    }


    private ResponseEntity<ProblemDetail> problemWithRetryAfter(
            String code,
            String title,
            String detail,
            long retryAfterSeconds,
            HttpServletRequest request) {
        ResponseEntity<ProblemDetail> response = problem(
                HttpStatus.TOO_MANY_REQUESTS, code, title, detail, request, null);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfterSeconds)))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(response.getBody());
    }

    private ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String code,
            String title,
            String detail,
            HttpServletRequest request,
            Map<String, List<String>> errors) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setType(URI.create("about:blank"));
        body.setTitle(title);
        body.setInstance(URI.create(request.getRequestURI()));
        body.setProperty("code", code);
        body.setProperty("timestamp", clock.instant());
        body.setProperty("path", request.getRequestURI());
        body.setProperty("correlationId", correlationId(request));
        if (errors != null) {
            body.setProperty("errors", errors);
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private String correlationId(HttpServletRequest request) {
        Object requestId = request.getAttribute(CorrelationFilter.REQUEST_ID);
        if (requestId != null) {
            return requestId.toString();
        }
        return MDC.get(CorrelationFilter.REQUEST_ID);
    }
}
