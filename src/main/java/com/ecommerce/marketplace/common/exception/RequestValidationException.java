package com.ecommerce.marketplace.common.exception;

import org.springframework.http.HttpStatus;

/** Invalid client input that Bean Validation can't express (e.g. Map request bodies): 400. */
public class RequestValidationException extends MarketplaceException {

    public RequestValidationException(String message) {
        super(message, "VALIDATION_FAILED", HttpStatus.BAD_REQUEST);
    }

    public RequestValidationException(String message, String errorCode) {
        super(message, errorCode, HttpStatus.BAD_REQUEST);
    }
}
