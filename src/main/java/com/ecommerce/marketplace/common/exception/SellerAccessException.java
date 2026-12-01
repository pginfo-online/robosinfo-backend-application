package com.ecommerce.marketplace.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 403 raised when a seller account exists but its status does not permit the action
 * (e.g. not yet VERIFIED, REJECTED or SUSPENDED). The error code lets clients route
 * the user to the right gating screen.
 */
public class SellerAccessException extends MarketplaceException {
    public SellerAccessException(String message, String errorCode) {
        super(message, errorCode, HttpStatus.FORBIDDEN);
    }
}
