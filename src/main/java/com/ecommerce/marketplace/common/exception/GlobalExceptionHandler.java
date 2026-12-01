package com.ecommerce.marketplace.common.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Global exception handler — converts all exceptions to RFC 7807 Problem Details.
 *
 * IMPORTANT: Spring Security's ExceptionTranslationFilter only handles AccessDeniedException
 * that propagate through the filter chain. When @PreAuthorize throws AuthorizationDeniedException
 * (a subclass of AccessDeniedException) inside a controller method, it bypasses the filter chain
 * and lands here. We must return 403 — NOT 500 — for both.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MarketplaceException.class)
    public ProblemDetail handleMarketplaceException(MarketplaceException ex) {
        log.warn("Business error: {} - {}", ex.getErrorCode(), ex.getMessage());

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
            ex.getHttpStatus(), ex.getMessage()
        );
        problem.setType(URI.create("https://api.marketplace.com/errors/" + ex.getErrorCode().toLowerCase().replace("_", "-")));
        problem.setTitle(ex.getErrorCode());
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errorCode", ex.getErrorCode());
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationErrors(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new HashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(error.getField(), error.getDefaultMessage());
        }

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
            HttpStatus.BAD_REQUEST, "Validation failed"
        );
        problem.setType(URI.create("https://api.marketplace.com/errors/validation-failed"));
        problem.setTitle("VALIDATION_FAILED");
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errorCode", "VALIDATION_FAILED");
        problem.setProperty("fieldErrors", fieldErrors);
        if (fieldErrors.size() == 1) problem.setDetail(fieldErrors.values().iterator().next());
        return problem;
    }

    private static ProblemDetail badRequest(String errorCode, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setType(URI.create("https://api.marketplace.com/errors/" + errorCode.toLowerCase().replace("_", "-")));
        problem.setTitle(errorCode);
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errorCode", errorCode);
        return problem;
    }

    /** Malformed JSON, wrong types or unknown enum values in the body: 400, not 500. */
    /** Two people changed the same order/item/shipment at once (@Version): the later one must reload and retry. */
    @ExceptionHandler({org.springframework.orm.ObjectOptimisticLockingFailureException.class, jakarta.persistence.OptimisticLockException.class})
    public ProblemDetail handleConcurrentUpdate(Exception ex) {
        log.info("Concurrent update rejected: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
            "Someone else just updated this. Refresh and try again.");
        problem.setType(URI.create("https://api.marketplace.com/errors/concurrent-update"));
        problem.setTitle("CONCURRENT_UPDATE");
        problem.setProperty("errorCode", "CONCURRENT_UPDATE");
        return problem;
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        log.debug("Unreadable request body: {}", ex.getMessage());
        String detail = "Request body is missing or malformed";
        if (ex.getCause() instanceof com.fasterxml.jackson.databind.exc.InvalidFormatException ife && !ife.getPath().isEmpty()) {
            detail = "Invalid value for '" + ife.getPath().get(ife.getPath().size() - 1).getFieldName() + "'";
        }
        return badRequest("MALFORMED_REQUEST", detail);
    }

    /** Bad UUID / number / enum in a path or query parameter. */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        return badRequest("INVALID_PARAMETER", "Invalid value for '" + ex.getName() + "'");
    }

    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ProblemDetail handleMissingParam(org.springframework.web.bind.MissingServletRequestParameterException ex) {
        return badRequest("MISSING_PARAMETER", "Missing required parameter '" + ex.getParameterName() + "'");
    }

    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    public ProblemDetail handleMissingPart(org.springframework.web.multipart.support.MissingServletRequestPartException ex) {
        return badRequest("MISSING_PARAMETER", "Missing required part '" + ex.getRequestPartName() + "'");
    }

    /** @Validated params and Spring 6.1+ method validation. */
    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(jakarta.validation.ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream().findFirst()
            .map(jakarta.validation.ConstraintViolation::getMessage).orElse("Validation failed");
        return badRequest("VALIDATION_FAILED", detail);
    }

    @ExceptionHandler(org.springframework.web.method.annotation.HandlerMethodValidationException.class)
    public ProblemDetail handleMethodValidation(org.springframework.web.method.annotation.HandlerMethodValidationException ex) {
        String detail = ex.getAllErrors().stream().findFirst()
            .map(org.springframework.context.MessageSourceResolvable::getDefaultMessage).orElse("Validation failed");
        return badRequest("VALIDATION_FAILED", detail);
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ProblemDetail handleNoResource(org.springframework.web.servlet.resource.NoResourceFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Not found");
        problem.setTitle("NOT_FOUND");
        problem.setProperty("errorCode", "NOT_FOUND");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ProblemDetail handleMethodNotAllowed(org.springframework.web.HttpRequestMethodNotSupportedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed");
        problem.setTitle("METHOD_NOT_ALLOWED");
        problem.setProperty("errorCode", "METHOD_NOT_ALLOWED");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Handles both legacy AccessDeniedException and Spring Security 6's
     * AuthorizationDeniedException (thrown by @PreAuthorize when the user lacks the
     * required role). Returns 403 — NOT 500.
     */
    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    public ProblemDetail handleAccessDeniedException(Exception ex) {
        // Log at DEBUG only — this is expected for unauthenticated/unauthorized users
        log.debug("Access denied: {}", ex.getMessage());

        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean anonymous = auth == null || !auth.isAuthenticated()
            || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken;
        if (anonymous) {
            ProblemDetail unauth = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Authentication required");
            unauth.setType(URI.create("https://api.marketplace.com/errors/unauthorized"));
            unauth.setTitle("UNAUTHORIZED");
            unauth.setProperty("timestamp", Instant.now());
            unauth.setProperty("errorCode", "UNAUTHORIZED");
            return unauth;
        }

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
            HttpStatus.FORBIDDEN, "You do not have permission to perform this action"
        );
        problem.setType(URI.create("https://api.marketplace.com/errors/access-denied"));
        problem.setTitle("ACCESS_DENIED");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedException(Exception ex) {
        log.error("Unexpected error", ex);

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
            HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred"
        );
        problem.setType(URI.create("https://api.marketplace.com/errors/internal-server-error"));
        problem.setTitle("INTERNAL_SERVER_ERROR");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
