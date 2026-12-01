package com.ecommerce.marketplace.common.exception;

import org.springframework.http.HttpStatus;

/** The payment gateway rejected or failed a call (bad credentials, outage). Returned as 502. */
public class PaymentGatewayException extends MarketplaceException {

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, "PAYMENT_GATEWAY_ERROR", HttpStatus.BAD_GATEWAY, cause);
    }

    /** No Razorpay keys on the server (503). */
    public static PaymentGatewayException notConfigured() {
        return new PaymentGatewayException("Online payments aren't set up on the server yet. Your order is saved; please try again shortly.");
    }

    private PaymentGatewayException(String message) {
        super(message, "PAYMENT_GATEWAY_NOT_CONFIGURED", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
