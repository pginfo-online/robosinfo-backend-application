package com.ecommerce.marketplace.fulfilment.model;

/**
 * One vocabulary for where an order item / shipment is, across seller- and warehouse-fulfilment. It is derived from the
 * existing OrderItem / Shipment state machines (which stay the source of truth) and is what the policy reasons about.
 */
public enum FulfilmentStatus {
    PLACED, PICKED, PACKED, SHIPPED, IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, FAILED, RETURNED, CANCELLED;

    public boolean isFinal() {
        return this == DELIVERED || this == RETURNED || this == CANCELLED;
    }

    /** Handed to the courier (or later), i.e. the customer can no longer cancel. */
    public boolean isShippedOrLater() {
        return this != CANCELLED && ordinal() >= SHIPPED.ordinal();
    }
}
